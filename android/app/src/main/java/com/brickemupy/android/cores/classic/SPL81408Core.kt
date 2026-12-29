package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Sunplus SPL81408 (scrambled 6502-derived) core
 * with SPL81408sound PWM/DAC & Timer0 tone-toggle synthesis (Tetris Nugget, etc.).
 */
class SPL81408Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    pullupExt: IntArray,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnection: DirectConnectionBinding?
) : KotlinClassicCore {

    internal data class DirectConnectionBinding(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size
    private val romMask = if (romSize > 0 && (romSize and (romSize - 1)) == 0) romSize - 1 else 0

    // Memory
    private val ram = ByteArray(CPURAM_SIZE)
    private val lcdRam = ByteArray(LCDRAM_SIZE)

    // CPU registers
    private var pc = 0
    private var sp = 0
    private var a = 0
    private var x = 0

    // Processor status flags (0 or 1)
    private var nf = 0
    private var vf = 0
    private var bf = 0
    private var df = 0
    private var ifFlag = 0
    private var zf = 0
    private var cf = 0

    // Clock / power / banking
    private var cpuEnbl = 1
    private var romBank = 0
    private var wakeupCtrl = 0
    private var wakeupReq = 0
    private var timeBase = 0
    private var timerCtrl = 0
    private var cpuCtrl = 0
    private var cpuDiv = 2
    private var clk32768Disable = 0
    private var clk32768Enable = true

    // Ports (CD=0, EF=1, AB=2)
    private val pullupExt = pullupExt.copyOf(PORT_COUNT)
    private val pdir = IntArray(PORT_COUNT)
    private val platch = IntArray(PORT_COUNT)
    private val portInput0 = IntArray(PORT_COUNT)
    private val portInput1 = IntArray(PORT_COUNT)

    // SFRs
    private var ioCtrl = 0
    private var intCtrl = 0
    private var ireq = 0
    private var sysCtrl = 0
    private var lcdCtrl = 0
    private var audioCh0Ctrl = 0
    private var audioCh0Data = 0

    // Timers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private val t2KhzStep = subClockDiv * (SUB_CLOCK / 2048).toDouble()
    private var t2KhzCounter = 0.0
    private var t2Khz = 0
    private var tm0 = 0.0
    private var tm0Reload = 0

    // Sound (SPL81408sound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)
    private var sndEnvelope = 0.0
    private var sndToggleState = 1

    // Execution counters
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Matrix input
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }

    init {
        internalReset()
    }

    // --- ROM Helpers ---

    private fun readRom(addr: Int): Int {
        if (romSize <= 0) return 0
        return if (romMask != 0) {
            rom[addr and romMask].toInt() and 0xFF
        } else {
            var idx = addr % romSize
            if (idx < 0) idx += romSize
            rom[idx].toInt() and 0xFF
        }
    }

    private fun readRomWordLsb(addr: Int): Int {
        return readRom(addr) or (readRom(addr + 1) shl 8)
    }

    private fun goVector(addr: Int) {
        pc = readRomWordLsb(addr)
    }

    // --- Reset ---

    private fun internalReset() {
        t2KhzCounter = 0.0
        t2Khz = 0
        tm0 = 0.0
        tm0Reload = 0

        pc = 0
        sp = 0
        a = 0
        x = 0

        setPs(0x04)

        cpuEnbl = 1

        ram.fill(0)
        lcdRam.fill(0)

        romBank = 0

        wakeupCtrl = 0
        wakeupReq = 0
        timeBase = 0
        timerCtrl = 0
        cpuCtrl = 0
        cpuDiv = 2
        clk32768Disable = 0
        clk32768Enable = true

        pdir.fill(0)
        platch.fill(0)

        ioCtrl = 0
        intCtrl = 0
        ireq = 0
        sysCtrl = 0
        lcdCtrl = 0
        audioCh0Ctrl = 0
        audioCh0Data = 0

        sndEnvelope = 0.0
        sndToggleState = 1

        goVector(VADDR_RESET)
    }

    override fun reset() {
        internalReset()
        instrCounter = 0L
        cycleCarry = 0.0
        matrixInput.clearPressed()
        audioQueue.clear()
    }

    // --- Sound (SPL81408sound) ---

    private fun soundSetData(ctrl: Int, data: Int) {
        if ((ctrl and IO_AUDIO_CTRL_ENBL) != 0) {
            if ((ctrl and IO_AUDIO_CTRL_TONE) != 0) {
                sndEnvelope = (data and 0xFF).toDouble() / 255.0
            } else {
                val amplitude = ((data and 0xFF).toDouble() / 128.0) - 1.0
                audioQueue.emitTone(SOUND_CHANNEL, 0.0, amplitude, totalCycles)
            }
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    private fun soundToggle() {
        sndToggleState = -sndToggleState
        audioQueue.emitTone(SOUND_CHANNEL, 0.0, sndToggleState * sndEnvelope, totalCycles)
    }

    // --- Ports & Inputs ---

    private fun portRead(port: Int): Int {
        val dir = pdir[port]
        return (((dir and platch[port]) or
            (dir.inv() and (portInput0[port].inv() and (portInput1[port] or pullupExt[port])))) and 0xFF)
    }

    private fun notifyPortOutput(port: Int) {
        val value = portRead(port)
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(port, value)
        }
        val dc = directConnection
        if (dc != null && port == dc.outputPort) {
            pinHandler(dc.inputPort, dc.inputMask, if ((value and dc.outputMask) != 0) 1 else 0)
        }
    }

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port == PORT_RES) {
            if (level == 0) internalReset()
            return
        }
        if (port !in 0 until PORT_COUNT) return
        val m = mask and 0xFF
        val prevPort = portRead(port)
        portInput0[port] = portInput0[port] and m.inv()
        portInput1[port] = portInput1[port] and m.inv()
        if (level == 0) {
            portInput0[port] = portInput0[port] or m
        } else if (level > 0) {
            portInput1[port] = portInput1[port] or m
        }

        val newPort = portRead(port)
        if (port == PORT_CD && (m and 0x2) != 0) {
            if ((prevPort and 0x2) > (newPort and 0x2)) {
                ireq = ireq or IO_INT_CTRL_EXT
            }
        }
        if (port == PORT_EF) {
            if (prevPort != newPort) {
                ireq = ireq or IO_INT_CTRL_EXT
                if (cpuEnbl == 0) {
                    wakeupReq = wakeupReq or IO_WAKEUP_CTRL_PORTEF
                    cpuEnbl = cpuEnbl or (wakeupCtrl and IO_WAKEUP_CTRL_PORTEF)
                }
            }
        }
    }

    override fun setButton(buttonName: String, pressed: Boolean) {
        val direct = directInputs[buttonName]
        if (direct != null) {
            pinHandler(direct.port, direct.mask, if (pressed) direct.level else -1)
        }
        matrixInput.setButton(buttonName, pressed)
    }

    // --- SFR I/O ---

    private fun readIo(addr: Int): Int {
        return when (addr) {
            0x00 -> pdir[PORT_CD]
            0x01 -> 0
            0x03 -> 0
            0x04 -> portRead(PORT_CD)
            0x05 -> portRead(PORT_EF)
            0x06 -> pdir[PORT_EF]
            0x07 -> romBank
            0x08 -> wakeupReq
            0x09 -> sysCtrl
            0x0A -> t2Khz and 0xFF
            0x0B -> timerCtrl
            0x0C -> clk32768Disable
            0x0D -> ireq
            0x0E -> cpuCtrl
            0x0F -> 0
            0x10 -> tm0.toInt() and 0xFF
            0x11 -> (tm0.toInt() ushr 8) and 0xFF
            0x12 -> 0
            0x18 -> lcdCtrl
            0x19, 0x1A -> 0
            0x1B -> audioCh0Ctrl
            0x1E, 0x1F -> 0
            else -> 0
        }
    }

    private fun writeIo(addr: Int, value: Int) {
        val v = value and 0xFF
        when (addr) {
            0x00 -> {
                pdir[PORT_CD] = v and IO_PORTCD_DIR_OUTPUT
                notifyPortOutput(PORT_CD)
            }
            0x01 -> {
                audioCh0Data = v
                soundSetData(audioCh0Ctrl, v)
            }
            0x03 -> {}
            0x04 -> {
                platch[PORT_CD] = v
                notifyPortOutput(PORT_CD)
            }
            0x05 -> {
                platch[PORT_EF] = v
                notifyPortOutput(PORT_EF)
            }
            0x06 -> {
                pdir[PORT_EF] = v
                notifyPortOutput(PORT_EF)
            }
            0x07 -> romBank = v
            0x08 -> {
                wakeupCtrl = v
                wakeupReq = 0
            }
            0x09 -> {
                cpuEnbl = 0
                sysCtrl = v
            }
            0x0A -> timeBase = v
            0x0B -> timerCtrl = v
            0x0C -> {
                clk32768Disable = v
                clk32768Enable = (v == 0)
            }
            0x0D -> {
                intCtrl = v
                ireq = 0
            }
            0x0E -> {
                cpuCtrl = v
                cpuDiv = 2 shl v.coerceIn(0, 29)
            }
            0x0F -> {} // Watchdog
            0x10 -> tm0Reload = (tm0Reload and 0xFF00) or v
            0x11 -> tm0Reload = (tm0Reload and 0x00FF) or (v shl 8)
            0x12 -> tm0 = tm0Reload.toDouble()
            0x18 -> lcdCtrl = v
            0x19 -> {}
            0x1A -> ireq = 0
            0x1B -> audioCh0Ctrl = v
            0x1E, 0x1F -> {}
        }
    }

    // --- Memory Access ---

    private fun writeMem(addr: Int, value: Int) {
        val v = value and 0xFF
        when {
            addr in LCDRAM_OFFSET until (LCDRAM_OFFSET + LCDRAM_SIZE) -> {
                lcdRam[addr - LCDRAM_OFFSET] = v.toByte()
            }
            addr in CPU_RAM_OFFSET until (CPU_RAM_OFFSET + CPURAM_SIZE) -> {
                ram[addr - CPU_RAM_OFFSET] = v.toByte()
            }
            else -> writeIo(addr, v)
        }
    }

    private fun readMem(addr: Int): Int {
        return when {
            addr in LCDRAM_OFFSET until (LCDRAM_OFFSET + LCDRAM_SIZE) -> {
                lcdRam[addr - LCDRAM_OFFSET].toInt() and 0xFF
            }
            addr in CPU_RAM_OFFSET until (CPU_RAM_OFFSET + CPURAM_SIZE) -> {
                ram[addr - CPU_RAM_OFFSET].toInt() and 0xFF
            }
            addr in SFR_OFFSET until (SFR_OFFSET + SFR_SIZE) -> {
                readIo(addr)
            }
            else -> {
                if (romBank != 0) readRom(addr) else readRom(addr and 0x7FFF)
            }
        }
    }

    // --- Processor Status & ALU ---

    private fun getPs(): Int {
        return (nf shl 7) or
            (vf shl 6) or
            (bf shl 4) or
            (df shl 3) or
            (ifFlag shl 2) or
            (zf shl 1) or
            cf
    }

    private fun setPs(ps: Int) {
        nf = (ps ushr 7) and 1
        vf = if ((ps and 0x40) != 0) 1 else 0
        bf = if ((ps and 0x10) != 0) 1 else 0
        df = if ((ps and 0x08) != 0) 1 else 0
        ifFlag = if ((ps and 0x04) != 0) 1 else 0
        zf = if ((ps and 0x02) != 0) 1 else 0
        cf = ps and 1
    }

    private fun adc(operand: Int) {
        val av = a
        var nv = av + operand + cf
        if (df != 0 && ((av and 0x0F) + (operand and 0x0F) + cf) > 9) {
            nv += 6
        }
        vf = (((av xor operand).inv() and (av xor nv)) ushr 7) and 1
        nf = (nv ushr 7) and 1
        if (df != 0 && nv > 0x99) {
            nv += 0x60
        }
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv > 255) 1 else 0
        a = nv and 0xFF
    }

    private fun sbc(operand: Int) {
        val av = a
        val borrow = if (cf == 0) 1 else 0
        var nv = av - operand - borrow
        if (df != 0) {
            if ((av and 0x0F) - (operand and 0x0F) - borrow < 0) {
                nv -= 6
            }
            if (nv < 0) {
                nv -= 0x60
            }
        }
        vf = (((av xor operand) and (av xor nv)) ushr 7) and 1
        nf = (nv ushr 7) and 1
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv >= 0) 1 else 0
        a = nv and 0xFF
    }

    // --- Interrupts & Timers ---

    private fun irq() {
        if (ifFlag == 0) {
            writeMem(sp, (pc ushr 8) and 0xFF)
            sp = (sp - 1) and 0xFF
            writeMem(sp, pc and 0xFF)
            sp = (sp - 1) and 0xFF
            writeMem(sp, getPs())
            sp = (sp - 1) and 0xFF
            ifFlag = 1
            goVector(VADDR_IRQ)
        }
    }

    private fun timersClock(execCycles: Double) {
        if ((timerCtrl and IO_TIMER_CTRL_COUNTER_MODE) == 0) {
            if ((timerCtrl and IO_TIMER_CTRL_ENABLE) != 0) {
                tm0 += execCycles
                while (tm0 > 65535.0) {
                    tm0 -= (65536 - tm0Reload).toDouble()
                    ireq = ireq or IO_INT_CTRL_TIMER0
                    if (cpuEnbl == 0) {
                        wakeupReq = wakeupReq or IO_WAKEUP_CTRL_TIMER0
                        cpuEnbl = cpuEnbl or (wakeupCtrl and IO_WAKEUP_CTRL_TIMER0)
                    }
                    if (audioCh0Ctrl == 0xC0) {
                        soundToggle()
                    }
                }
            }
        }

        t2KhzCounter -= execCycles
        while (t2KhzCounter <= 0.0) {
            t2KhzCounter += t2KhzStep
            t2Khz = (t2Khz + 1) and 0x7FFFFFFF
            ireq = ireq or IO_INT_CTRL_CLK2K

            if ((t2Khz and 0x0F) == 0) { // % (2048 // 128) == % 16
                ireq = ireq or IO_INT_CTRL_CLK128

                val tbHDiv = 2048 ushr ((timeBase and IO_TIMEBASE_H_MASK) + 2)
                if ((t2Khz % tbHDiv) == 0) {
                    ireq = ireq or IO_INT_CTRL_TIME_BASEH
                    if (cpuEnbl == 0) {
                        wakeupReq = wakeupReq or IO_WAKEUP_CTRL_TIME_BASEH
                        cpuEnbl = cpuEnbl or (wakeupCtrl and IO_WAKEUP_CTRL_TIME_BASEH)
                    }

                    val tbLDiv = 2048 ushr (if ((timeBase and IO_TIMEBASE_L_1) == 0) 1 else 0)
                    if ((t2Khz % tbLDiv) == 0) {
                        ireq = ireq or IO_INT_CTRL_TIME_BASEL
                        if (cpuEnbl == 0) {
                            wakeupReq = wakeupReq or IO_WAKEUP_CTRL_TIME_BASEL
                            cpuEnbl = cpuEnbl or (wakeupCtrl and IO_WAKEUP_CTRL_TIME_BASEL)
                        }
                    }
                }
            }
        }
    }

    // --- Main Loop ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            val execCycles: Double
            if (cpuEnbl != 0) {
                val op = readRom(pc)
                pc = (pc + 1) and 0xFFFF
                execCycles = (executeOpcode(op) * cpuDiv).toDouble()
                instrCounter++
                totalCycles += execCycles
                timersClock(execCycles)
                if (ifFlag == 0 && (ireq and intCtrl) != 0) {
                    irq()
                }
            } else if (clk32768Enable) {
                execCycles = subClockDiv
                totalCycles += execCycles
                timersClock(execCycles)
            } else {
                execCycles = subClockDiv
                totalCycles += execCycles
            }

            remaining -= execCycles
        }

        cycleCarry = -remaining
    }

    private fun branch(cond: Boolean): Int {
        if (cond) {
            val rel = readRom(pc)
            pc = (pc + 1) and 0xFFFF
            val prevPc = pc
            pc = (pc + rel - ((rel and 0x80) shl 1)) and 0xFFFF
            return 3 + (if ((pc xor prevPc) > 255) 1 else 0)
        }
        pc = (pc + 1) and 0xFFFF
        return 2
    }

    private fun executeOpcode(op: Int): Int {
        return when (op) {
            0x00 -> { // BRK
                bf = 1
                pc = (pc + 1) and 0xFFFF
                irq()
                7
            }
            0x02 -> { // RTI
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = pc or (readMem(sp) shl 8)
                6
            }
            0x05 -> { // ORA zp
                a = a or readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x07 -> { // EOR zp
                a = a xor readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x08 -> branch(nf == 0) // BPL
            0x0A -> branch(vf == 0) // BVC
            0x0F -> { // EOR zp,X
                a = a xor readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x10 -> { // JSR abs
                val ret = (pc + 1) and 0xFFFF
                writeMem(sp, (ret ushr 8) and 0xFF)
                sp = (sp - 1) and 0xFF
                writeMem(sp, ret and 0xFF)
                sp = (sp - 1) and 0xFF
                pc = readRomWordLsb(pc)
                6
            }
            0x11 -> { // BIT zp
                val m = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                3
            }
            0x12 -> { // RTS
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = ((pc or (readMem(sp) shl 8)) + 1) and 0xFFFF
                6
            }
            0x15 -> { // AND zp
                a = a and readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x17 -> { // ADC zp
                adc(readMem(readRom(pc))); pc = (pc + 1) and 0xFFFF
                3
            }
            0x18 -> branch(nf != 0) // BMI
            0x1A -> branch(vf != 0) // BVS
            0x24 -> { // STA (zp,X)
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val ea = readMem((zp + x) and 0xFF) or (readMem((zp + x + 1) and 0xFF) shl 8)
                writeMem(ea, a)
                6
            }
            0x25 -> { // STA zp
                writeMem(readRom(pc), a); pc = (pc + 1) and 0xFFFF
                3
            }
            0x27 -> { // CMP zp
                val diff = a - readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0x28 -> branch(cf == 0) // BCC
            0x2A -> branch(zf == 0) // BNE
            0x2D -> { // STA zp,X
                writeMem((readRom(pc) + x) and 0xFF, a); pc = (pc + 1) and 0xFFFF
                4
            }
            0x2F -> { // CMP zp,X
                val diff = a - readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                4
            }
            0x32 -> { // CPX imm
                val diff = x - readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0x33 -> { // CPX zp
                val diff = x - readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0x34 -> { // LDA (zp,X)
                val v = readRom(pc) + x; pc = (pc + 1) and 0xFFFF
                a = readMem(readMem(v and 0xFF) or (readMem((v + 1) and 0xFF) shl 8))
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                6
            }
            0x35 -> { // LDA zp
                a = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x37 -> { // SBC zp
                sbc(readMem(readRom(pc))); pc = (pc + 1) and 0xFFFF
                3
            }
            0x38 -> branch(cf != 0) // BCS
            0x3A -> branch(zf != 0) // BEQ
            0x3D -> { // LDA zp,X
                a = readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x40 -> { // PHP
                writeMem(sp, getPs())
                sp = (sp - 1) and 0xFF
                3
            }
            0x42 -> { // PHA
                writeMem(sp, a)
                sp = (sp - 1) and 0xFF
                3
            }
            0x43 -> { pc = readRomWordLsb(pc); 3 } // JMP abs
            0x44 -> { // ORA imm
                a = a or readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x46 -> { // EOR imm
                a = a xor readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x48 -> { cf = 0; 2 } // CLC
            0x4A -> { ifFlag = 0; 2 } // CLI
            0x50 -> { // PLP
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                4
            }
            0x51 -> { // BIT abs
                val m = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                4
            }
            0x52 -> { // PLA
                sp = (sp + 1) and 0xFF
                a = readMem(sp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x53 -> { // JMP ind
                val ptr = readRomWordLsb(pc)
                pc = readMem(ptr) or (readMem((ptr + 1) and 0xFFFF) shl 8)
                6
            }
            0x54 -> { // AND imm
                a = a and readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x56 -> { // ADC imm
                adc(readRom(pc)); pc = (pc + 1) and 0xFFFF
                2
            }
            0x58 -> { cf = 1; 2 } // SEC
            0x5A -> { ifFlag = 1; 2 } // SEI
            0x66 -> { // CMP imm
                val diff = a - readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0x72 -> { // INX
                x = (x + 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0x74 -> { // LDA imm
                a = readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x75 -> { // LDA abs
                a = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x76 -> { // SBC imm
                sbc(readRom(pc)); pc = (pc + 1) and 0xFFFF
                2
            }
            0x78 -> { vf = 0; 2 } // CLV
            0x7A -> { df = 1; 2 } // SED
            0x7D -> { // LDA abs,X
                val base = readRomWordLsb(pc); pc = (pc + 2) and 0xFFFF
                val ea = (base + x) and 0xFFFF
                a = readMem(ea)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4 + (if ((base xor ea) > 255) 1 else 0)
            }
            0x91 -> { // ROL zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) shl 1) or cf
                writeMem(zp, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if ((nv and 0xFF) == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                5
            }
            0x93 -> { // ROR zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val prev = readMem(zp)
                writeMem(zp, (prev ushr 1) or (cf shl 7))
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                5
            }
            0xA1 -> { // STX zp
                writeMem(readRom(pc), x); pc = (pc + 1) and 0xFFFF
                3
            }
            0xA3 -> { // DEC zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) - 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xAB -> { // DEC zp,X
                val ea = (readRom(pc) + x) and 0xFF; pc = (pc + 1) and 0xFFFF
                val nv = (readMem(ea) - 1) and 0xFF
                writeMem(ea, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                6
            }
            0xB0 -> { // LDX imm
                x = readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xB1 -> { // LDX zp
                x = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                3
            }
            0xB3 -> { // INC zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) + 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xD0 -> { // ROL A
                val nv = (a shl 1) or cf
                a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if (a == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                2
            }
            0xD2 -> { // ROR A
                val prev = a
                a = (prev ushr 1) or (cf shl 7)
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                2
            }
            0xE0 -> { // TXA
                a = x
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0xE1 -> { // STX abs
                writeMem(readRomWordLsb(pc), x); pc = (pc + 2) and 0xFFFF
                4
            }
            0xE2 -> { // DEX
                x = (x - 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xE8 -> { sp = x; 2 } // TXS
            0xF0 -> { // TAX
                x = a
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xF1 -> { // LDX abs
                x = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                4
            }
            0xF2 -> 2 // NOP
            0xF8 -> { // TSX
                x = sp
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            else -> 2 // illegal / dummy
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        if (cpuEnbl != 0 || clk32768Enable) {
            if ((lcdCtrl and IO_LCD_CTRL_STATE) == 0) {
                return lcdRam.copyOf()
            } else if ((lcdCtrl and IO_LCD_CTRL_ALL_OFF) == 0) {
                return FULL_VRAM.copyOf()
            }
        }
        return EMPTY_VRAM.copyOf()
    }

    override fun drainAudioEvents(wallTimeSec: Double): ByteArray {
        return audioQueue.drainToBatch(wallTimeSec, totalCycles)
    }

    override fun syncClockNow(
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int,
        force: Boolean
    ): Pair<Boolean, String> {
        return false to "This handheld does not have a syncable real-time clock"
    }

    // --- Binary State Export / Import ("KTSP81") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(512)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(sp)
        w.putByte(a)
        w.putByte(x)
        w.putByte(getPs())

        w.putByte(cpuEnbl)
        w.putByte(romBank)
        w.putByte(wakeupCtrl)
        w.putByte(wakeupReq)
        w.putByte(timeBase)
        w.putByte(timerCtrl)
        w.putByte(cpuCtrl)
        w.putInt(cpuDiv)
        w.putByte(clk32768Disable)
        w.putBool(clk32768Enable)

        w.putIntArray(pdir)
        w.putIntArray(platch)

        w.putByte(ioCtrl)
        w.putByte(intCtrl)
        w.putByte(ireq)
        w.putByte(sysCtrl)
        w.putByte(lcdCtrl)
        w.putByte(audioCh0Ctrl)
        w.putByte(audioCh0Data)

        w.putDouble(t2KhzCounter)
        w.putInt(t2Khz)
        w.putDouble(tm0)
        w.putInt(tm0Reload)

        w.putDouble(sndEnvelope)
        w.putInt(sndToggleState)

        w.putLong(instrCounter)
        w.putBytes(ram)
        w.putBytes(lcdRam)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nPc = r.getInt() and 0xFFFF
            val nSp = r.getByte() and 0xFF
            val nA = r.getByte() and 0xFF
            val nX = r.getByte() and 0xFF
            val nPs = r.getByte() and 0xFF

            val nCpuEnbl = r.getByte() and 0xFF
            val nRomBank = r.getByte() and 0xFF
            val nWakeupCtrl = r.getByte() and 0xFF
            val nWakeupReq = r.getByte() and 0xFF
            val nTimeBase = r.getByte() and 0xFF
            val nTimerCtrl = r.getByte() and 0xFF
            val nCpuCtrl = r.getByte() and 0xFF
            val nCpuDiv = r.getInt().coerceAtLeast(1)
            val nClk32Dis = r.getByte() and 0xFF
            val nClk32En = r.getBool()

            val nPdir = IntArray(PORT_COUNT)
            val nPlatch = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPdir) || !r.readIntArrayInto(nPlatch)) return false

            val nIoCtrl = r.getByte() and 0xFF
            val nIntCtrl = r.getByte() and 0xFF
            val nIreq = r.getByte() and 0xFF
            val nSysCtrl = r.getByte() and 0xFF
            val nLcdCtrl = r.getByte() and 0xFF
            val nAudioCtrl = r.getByte() and 0xFF
            val nAudioData = r.getByte() and 0xFF

            val nT2KhzCounter = r.getDouble()
            val nT2Khz = r.getInt() and 0x7FFFFFFF
            val nTm0 = r.getDouble()
            val nTm0Reload = r.getInt() and 0xFFFF

            val nSndEnv = r.getDouble()
            val nSndToggle = if (r.getInt() >= 0) 1 else -1

            val nInstr = r.getLong()
            val nRam = ByteArray(CPURAM_SIZE)
            val nLcdRam = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nLcdRam)) return false

            pc = nPc
            sp = nSp
            a = nA
            x = nX
            setPs(nPs)

            cpuEnbl = nCpuEnbl
            romBank = nRomBank
            wakeupCtrl = nWakeupCtrl
            wakeupReq = nWakeupReq
            timeBase = nTimeBase
            timerCtrl = nTimerCtrl
            cpuCtrl = nCpuCtrl
            cpuDiv = nCpuDiv
            clk32768Disable = nClk32Dis
            clk32768Enable = nClk32En

            for (i in 0 until PORT_COUNT) {
                pdir[i] = nPdir[i] and 0xFF
                platch[i] = nPlatch[i] and 0xFF
            }

            ioCtrl = nIoCtrl
            intCtrl = nIntCtrl
            ireq = nIreq
            sysCtrl = nSysCtrl
            lcdCtrl = nLcdCtrl
            audioCh0Ctrl = nAudioCtrl
            audioCh0Data = nAudioData

            t2KhzCounter = nT2KhzCounter
            t2Khz = nT2Khz
            tm0 = nTm0
            tm0Reload = nTm0Reload

            sndEnvelope = nSndEnv
            sndToggleState = nSndToggle

            instrCounter = nInstr
            System.arraycopy(nRam, 0, ram, 0, CPURAM_SIZE)
            System.arraycopy(nLcdRam, 0, lcdRam, 0, LCDRAM_SIZE)

            matrixInput.clearPressed()
            cycleCarry = 0.0
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTSP81"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768

        private const val SFR_OFFSET = 0x00
        private const val SFR_SIZE = 0x20
        private const val LCDRAM_OFFSET = 0x20
        private const val LCDRAM_SIZE = 0x1D
        private const val CPU_RAM_OFFSET = 0x60
        private const val CPURAM_SIZE = 0xA0

        private const val VADDR_NMI = 0x7FFA
        private const val VADDR_RESET = 0x7FFC
        private const val VADDR_IRQ = 0x7FFE

        private const val IO_TIMER_CTRL_ENABLE = 0x80
        private const val IO_TIMER_CTRL_COUNTER_MODE = 0x10

        private const val IO_PORTCD_DIR_OUTPUT = 0x0F

        private const val IO_WAKEUP_CTRL_PORTEF = 0x01
        private const val IO_WAKEUP_CTRL_TIME_BASEL = 0x02
        private const val IO_WAKEUP_CTRL_TIMER0 = 0x04
        private const val IO_WAKEUP_CTRL_TIME_BASEH = 0x08

        private const val IO_INT_CTRL_EXT = 0x01
        private const val IO_INT_CTRL_CLK2K = 0x02
        private const val IO_INT_CTRL_CLK128 = 0x04
        private const val IO_INT_CTRL_TIME_BASEL = 0x08
        private const val IO_INT_CTRL_TIME_BASEH = 0x10
        private const val IO_INT_CTRL_TIMER0 = 0x40

        private const val IO_TIMEBASE_H_MASK = 0x03
        private const val IO_TIMEBASE_L_1 = 0x80

        private const val IO_LCD_CTRL_STATE = 0x0C
        private const val IO_LCD_CTRL_ALL_OFF = 0x08

        private const val IO_AUDIO_CTRL_ENBL = 0x80
        private const val IO_AUDIO_CTRL_TONE = 0x40
        private const val SOUND_CHANNEL = 0

        private val EMPTY_VRAM = ByteArray(LCDRAM_SIZE)
        private val FULL_VRAM = ByteArray(LCDRAM_SIZE) { 0xFF.toByte() }

        internal const val PORT_CD = 0
        internal const val PORT_EF = 1
        internal const val PORT_AB = 2
        internal const val PORT_COUNT = 3
        internal const val PORT_RES = 3

        internal fun portId(name: String): Int = when (name) {
            "CD" -> PORT_CD
            "EF" -> PORT_EF
            "AB" -> PORT_AB
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): SPL81408Core {
            val pullupExt = intArrayOf(0, 0, 0)
            maskOptions.optJSONObject("port_pullup")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val p = portId(k)
                    if (p in 0 until PORT_COUNT) {
                        pullupExt[p] = obj.optInt(k, 0) and 0xFF
                    }
                }
            }

            val directInputs = HashMap<String, DirectButtonBinding>()
            peripherals.optJSONObject("direct_input")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val btn = keys.next()
                    val entry = obj.optJSONObject(btn) ?: continue
                    val port = portId(entry.optString("port", ""))
                    if (port >= 0) {
                        directInputs[btn] = DirectButtonBinding(
                            port = port,
                            mask = entry.optInt("mask", 0),
                            level = entry.optInt("level", 0)
                        )
                    }
                }
            }

            val matrixInputs = HashMap<String, MatrixButtonBinding>()
            peripherals.optJSONObject("matrix_input")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val btn = keys.next()
                    val entry = obj.optJSONObject(btn) ?: continue
                    val levelObj = entry.optJSONObject("level") ?: continue
                    val port = portId(entry.optString("port", ""))
                    val levelPort = portId(levelObj.optString("port", ""))
                    if (port >= 0 && levelPort >= 0) {
                        matrixInputs[btn] = MatrixButtonBinding(
                            port = port,
                            mask = entry.optInt("mask", 0),
                            levelPort = levelPort,
                            levelMask = levelObj.optInt("mask", 0)
                        )
                    }
                }
            }

            val directConn = peripherals.optJSONObject("direct_connection")?.let { dc ->
                val inp = dc.optJSONObject("input")
                val out = dc.optJSONObject("output")
                if (inp != null && out != null) {
                    val inPort = portId(inp.optString("port", ""))
                    val outPort = portId(out.optString("port", ""))
                    if (inPort >= 0 && outPort >= 0) {
                        DirectConnectionBinding(
                            inputPort = inPort,
                            inputMask = inp.optInt("mask", 0),
                            outputPort = outPort,
                            outputMask = out.optInt("mask", 0)
                        )
                    } else null
                } else null
            }

            return SPL81408Core(
                rom = romBytes,
                clockHz = clockHz,
                pullupExt = pullupExt,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnection = directConn
            )
        }
    }
}
