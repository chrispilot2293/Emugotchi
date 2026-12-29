package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Sunplus SPLB20 (6502-derived) core
 * with SPLB20sound tone synthesis
 * (Apollo 8-in-1, Apollo 2-in-1, Apollo Prince & Princess, BigCat 9-in-1, Elfin Twins, Gyaoppi 9-in-1, etc.).
 */
class SPLB20Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    private val nonCrystalMode: Int,
    private val pullupExtPa: Int,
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
    private val romOffset = ADDRESS_SPACE_SIZE - romSize

    // Memory
    private val ram = ByteArray(CPURAM_SIZE)
    private val dataRam = ByteArray(DATARAM_SIZE)
    private val lcdRam = ByteArray(LCDRAM_SIZE)

    // CPU registers
    private var pc = 0
    private var sp = 0
    private var a = 0
    private var x = 0
    private var y = 0

    // Processor status flags (0 or 1)
    private var nf = 0
    private var vf = 0
    private var bf = 0
    private var df = 0
    private var ifFlag = 0
    private var zf = 0
    private var cf = 0

    // Power / clock state
    private var roscEnbl = 1
    private var cpuEnbl = 1
    private var clk32kEnbl = 1

    // Port A registers
    private var pcfgPa = 0
    private var pdirPa = 0
    private var pullupPa = 0
    private var platchPa = 0
    private var portInput0Pa = 0
    private var portInput1Pa = 0

    // SFRs
    private var lcdCfg = 0
    private var lcdBias = 0
    private var sysCtrl = 0
    private var intCfg = 0
    private var ireq = 0
    private var tc = 0
    private var tcPreset = 0
    private var prescalar = 0
    private var keyscanCtrl = 0

    // Timers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private var timerCounter = 0.0
    private var t2HzCounter = 0.0
    private var t128HzCounter = 0.0

    // Sound (SPLB20sound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 256)
    private var sndTcDiv = 1
    private var sndClockDiv = 1.0
    private var sndEnable = false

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
        timerCounter = 0.0
        t2HzCounter = 0.0
        t128HzCounter = 0.0

        pc = 0
        sp = 0
        a = 0
        x = 0
        y = 0

        setPs(0x04)

        roscEnbl = 1
        cpuEnbl = 1
        clk32kEnbl = 1

        ram.fill(0)
        dataRam.fill(0)
        lcdRam.fill(0)

        pcfgPa = 0
        pdirPa = 0
        pullupPa = 0
        platchPa = 0

        lcdCfg = 0
        lcdBias = 0
        sysCtrl = 0
        intCfg = 0
        ireq = 0

        tc = 0
        tcPreset = 0
        prescalar = 0
        keyscanCtrl = 0

        sndTcDiv = 1
        sndClockDiv = 1.0
        soundSetEnable(false)
        goVector(VADDR_RESET)
    }

    override fun reset() {
        internalReset()
        instrCounter = 0L
        cycleCarry = 0.0
        matrixInput.clearPressed()
        audioQueue.clear()
    }

    // --- Sound (SPLB20sound) ---

    private fun soundSetClockDiv(clockDiv: Double) {
        sndClockDiv = clockDiv
        soundUpdateTone()
    }

    private fun soundSetTcDiv(tcDiv: Int) {
        sndTcDiv = (tcDiv and 0xFF) + 1
        soundUpdateTone()
    }

    private fun soundSetEnable(enable: Boolean) {
        sndEnable = enable
        soundUpdateTone()
    }

    private fun soundUpdateTone() {
        if (sndTcDiv > 1 && sndEnable && sndClockDiv > 0.0) {
            val freq = clockHz.toDouble() / sndClockDiv / sndTcDiv.toDouble()
            audioQueue.emitTone(SOUND_CHANNEL, freq, SQUARENESS_FACTOR, totalCycles)
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    // --- Ports & Inputs ---

    private fun portReadPa(): Int {
        return (((pdirPa.inv() and platchPa) or
            (pdirPa and (portInput0Pa.inv() and (portInput1Pa or pullupPa or pullupExtPa)))) and 0xFF)
    }

    private fun notifyPortOutputPa() {
        val value = portReadPa()
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(PORT_PA, value)
        }
        val dc = directConnection
        if (dc != null && dc.outputPort == PORT_PA) {
            pinHandler(dc.inputPort, dc.inputMask, if ((value and dc.outputMask) != 0) 1 else 0)
        }
    }

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port == PORT_RES) {
            if (level == 0) internalReset()
            return
        }
        if (port != PORT_PA) return
        val m = mask and 0xFF
        val prevPort = portReadPa()
        portInput0Pa = portInput0Pa and m.inv()
        portInput1Pa = portInput1Pa and m.inv()
        if (level == 0) {
            portInput0Pa = portInput0Pa or m
        } else if (level > 0) {
            portInput1Pa = portInput1Pa or m
        }
        if (prevPort != portReadPa()) {
            if (level == 0) {
                if ((m and 0xFE) != 0) {
                    if ((intCfg and IO_INT_CFG_NORMALKEY_INT) != 0) {
                        ireq = ireq or IO_INT_CFG_NORMALKEY_INT
                        nmi()
                    }
                }
                if ((m and 0x01) != 0) {
                    if ((intCfg and IO_INT_CFG_POWERKEY_INT) != 0) {
                        ireq = ireq or IO_INT_CFG_POWERKEY_INT
                        nmi()
                    }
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
            0x70 -> lcdCfg
            0x71 -> pdirPa
            0x72 -> pcfgPa
            0x73 -> portReadPa()
            0x74, 0x75 -> 0
            0x76 -> lcdBias
            0x77, 0x78 -> 0
            0x79 -> {
                val buf = ireq or (intCfg and 0x80)
                ireq = 0
                buf
            }
            0x7A -> sysCtrl
            0x7B -> tcPreset
            0x7C -> prescalar
            0x7E -> keyscanCtrl
            0x7F -> 0
            else -> 0
        }
    }

    private fun writeIo(addr: Int, value: Int) {
        val v = value and 0xFF
        when (addr) {
            0x70 -> lcdCfg = v
            0x71 -> {
                pdirPa = v
                notifyPortOutputPa()
            }
            0x72 -> {
                pcfgPa = v
                soundSetEnable((v and 0xC0) == 0xC0)
            }
            0x73 -> {
                platchPa = v
                notifyPortOutputPa()
            }
            0x74, 0x75 -> {}
            0x76 -> lcdBias = v
            0x77, 0x78 -> {}
            0x79 -> intCfg = v
            0x7A -> { // System_Ctrl
                roscEnbl = if (((sysCtrl or v.inv()) and IO_SYS_CTRL_ROSC_STOP) != 0) 1 else 0
                cpuEnbl = if (((sysCtrl or v.inv()) and IO_SYS_CTRL_CPU_STOP) != 0) 1 else 0
                sysCtrl = v
                if ((roscEnbl == 0 && nonCrystalMode != 0) || (v and IO_SYS_CTRL_TIMER_ENBL) == 0) {
                    soundSetEnable(false)
                } else {
                    soundSetEnable((pcfgPa and 0xC0) == 0xC0)
                }
            }
            0x7B -> {
                tcPreset = v
                soundSetTcDiv(v)
            }
            0x7C -> {
                prescalar = v
                soundSetClockDiv((1L shl v.coerceIn(0, 30)).toDouble())
            }
            0x7E -> keyscanCtrl = v
            0x7F -> {} // Watchdog clear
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
            addr >= DATARAM_OFFSET && (addr and 0x8FFF) < DATARAM_SIZE -> {
                dataRam[addr and 0xFFF] = v.toByte()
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
            addr >= DATARAM_OFFSET && (addr and 0x8FFF) < DATARAM_SIZE -> {
                dataRam[addr and 0xFFF].toInt() and 0xFF
            }
            addr in SFR_OFFSET until (SFR_OFFSET + SFR_SIZE) -> {
                readIo(addr)
            }
            addr >= romOffset -> {
                readRom(addr - romOffset)
            }
            else -> 0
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
        writeMem(sp, (pc ushr 8) and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(sp, pc and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(sp, getPs())
        sp = (sp - 1) and 0xFF
        ifFlag = 1
        goVector(VADDR_IRQ)
    }

    private fun nmi() {
        if ((intCfg and IO_INT_CFG_NMI_ENBL) != 0) {
            if (roscEnbl != 0 && cpuEnbl != 0) {
                writeMem(sp, (pc ushr 8) and 0xFF)
                sp = (sp - 1) and 0xFF
                writeMem(sp, pc and 0xFF)
                sp = (sp - 1) and 0xFF
                writeMem(sp, getPs())
                sp = (sp - 1) and 0xFF
                goVector(VADDR_NMI)
                sysCtrl = sysCtrl and 0x3.inv()
            } else {
                if ((sysCtrl and IO_SYS_CTRL_32K_ENBL) != 0) {
                    sysCtrl = sysCtrl or 0x1
                } else {
                    sysCtrl = sysCtrl or 0x3
                }
                cpuEnbl = 1
                roscEnbl = 1
                intCfg = intCfg and IO_INT_CFG_NMI_ENBL.inv()
                goVector(VADDR_RESET)
            }
        }
    }

    private fun timersClock(execCycles: Double) {
        val prescalarDiv = (1L shl prescalar.coerceIn(0, 30)).toDouble()

        if ((sysCtrl and IO_SYS_CTRL_TIMER_ENBL) != 0) {
            timerCounter -= execCycles
            while (timerCounter <= 0.0) {
                timerCounter += prescalarDiv
                tc -= 1
                if (tc < 0) {
                    tc = tcPreset
                    if ((intCfg and IO_INT_CFG_COUNTER_INT) != 0) {
                        ireq = ireq or IO_INT_CFG_COUNTER_INT
                        nmi()
                    }
                }
            }
        }

        val t2Step = (if (nonCrystalMode != 0) prescalarDiv else subClockDiv) * (SUB_CLOCK / 2).toDouble()
        t2HzCounter -= execCycles
        while (t2HzCounter <= 0.0) {
            t2HzCounter += t2Step
            if ((intCfg and IO_INT_CFG_T2HZ_INT) != 0) {
                ireq = ireq or IO_INT_CFG_T2HZ_INT
                nmi()
            }
        }

        val t128Step = (if (nonCrystalMode != 0) prescalarDiv else subClockDiv) * (SUB_CLOCK / 128).toDouble()
        t128HzCounter -= execCycles
        while (t128HzCounter <= 0.0) {
            t128HzCounter += t128Step
            if ((intCfg and IO_INT_CFG_T128HZ_INT) != 0) {
                ireq = ireq or IO_INT_CFG_T128HZ_INT
                nmi()
            }
        }
    }

    // --- Main Loop ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            var execCycles = MCLOCK_DIV.toDouble()
            if (roscEnbl != 0) {
                if (cpuEnbl != 0) {
                    val op = readRom(pc)
                    pc = (pc + 1) and 0xFFFF
                    execCycles = executeOpcode(op).toDouble()
                    instrCounter++
                }
                timersClock(execCycles)
            } else if ((sysCtrl and IO_SYS_CTRL_32K_ENBL) != 0) {
                execCycles = subClockDiv
                timersClock(execCycles)
            }

            totalCycles += execCycles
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
            0x05 -> { // ORA zp
                a = a or readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x08 -> { // PHP
                writeMem(sp, getPs())
                sp = (sp - 1) and 0xFF
                3
            }
            0x09 -> { // ORA imm
                a = a or readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x10 -> branch(nf == 0) // BPL
            0x18 -> { cf = 0; 2 } // CLC
            0x20 -> { // JSR abs
                val ret = (pc + 1) and 0xFFFF
                writeMem(sp, (ret ushr 8) and 0xFF)
                sp = (sp - 1) and 0xFF
                writeMem(sp, ret and 0xFF)
                sp = (sp - 1) and 0xFF
                pc = readRomWordLsb(pc)
                6
            }
            0x24 -> { // BIT zp
                val m = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                3
            }
            0x25 -> { // AND zp
                a = a and readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x26 -> { // ROL zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) shl 1) or cf
                writeMem(zp, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if ((nv and 0xFF) == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                5
            }
            0x28 -> { // PLP
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                4
            }
            0x29 -> { // AND imm
                a = a and readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x2A -> { // ROL A
                val nv = (a shl 1) or cf
                a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if (a == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                2
            }
            0x2C -> { // BIT abs
                val m = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                4
            }
            0x30 -> branch(nf != 0) // BMI
            0x38 -> { cf = 1; 2 } // SEC
            0x40 -> { // RTI
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = pc or (readMem(sp) shl 8)
                6
            }
            0x45 -> { // EOR zp
                a = a xor readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x48 -> { // PHA
                writeMem(sp, a)
                sp = (sp - 1) and 0xFF
                3
            }
            0x49 -> { // EOR imm
                a = a xor readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x4C -> { pc = readRomWordLsb(pc); 3 } // JMP abs
            0x50 -> branch(vf == 0) // BVC
            0x55 -> { // EOR zp,X
                a = a xor readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x58 -> { ifFlag = 0; 2 } // CLI
            0x60 -> { // RTS
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = ((pc or (readMem(sp) shl 8)) + 1) and 0xFFFF
                6
            }
            0x65 -> { // ADC zp
                adc(readMem(readRom(pc))); pc = (pc + 1) and 0xFFFF
                3
            }
            0x66 -> { // ROR zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val prev = readMem(zp)
                writeMem(zp, (prev ushr 1) or (cf shl 7))
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                5
            }
            0x68 -> { // PLA
                sp = (sp + 1) and 0xFF
                a = readMem(sp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x69 -> { // ADC imm
                adc(readRom(pc)); pc = (pc + 1) and 0xFFFF
                2
            }
            0x6A -> { // ROR A
                val prev = a
                a = (prev ushr 1) or (cf shl 7)
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                2
            }
            0x6C -> { // JMP ind
                val ptr = readRomWordLsb(pc)
                pc = readMem(ptr) or (readMem((ptr + 1) and 0xFFFF) shl 8)
                6
            }
            0x70 -> branch(vf != 0) // BVS
            0x78 -> { ifFlag = 1; 2 } // SEI
            0x81 -> { // STA (zp,X)
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val ea = readMem((zp + x) and 0xFF) or (readMem((zp + x + 1) and 0xFF) shl 8)
                writeMem(ea, a)
                6
            }
            0x85 -> { // STA zp
                writeMem(readRom(pc), a); pc = (pc + 1) and 0xFFFF
                3
            }
            0x86 -> { // STX zp
                writeMem(readRom(pc), x); pc = (pc + 1) and 0xFFFF
                3
            }
            0x8A -> { // TXA
                a = x
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x8E -> { // STX abs
                writeMem(readRomWordLsb(pc), x); pc = (pc + 2) and 0xFFFF
                4
            }
            0x90 -> branch(cf == 0) // BCC
            0x95 -> { // STA zp,X
                writeMem((readRom(pc) + x) and 0xFF, a); pc = (pc + 1) and 0xFFFF
                4
            }
            0x9A -> { sp = x; 2 } // TXS
            0xA1 -> { // LDA (zp,X)
                val v = readRom(pc) + x; pc = (pc + 1) and 0xFFFF
                a = readMem(readMem(v and 0xFF) or (readMem((v + 1) and 0xFF) shl 8))
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                6
            }
            0xA2 -> { // LDX imm
                x = readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xA5 -> { // LDA zp
                a = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0xA6 -> { // LDX zp
                x = readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                3
            }
            0xA9 -> { // LDA imm
                a = readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0xAA -> { // TAX
                x = a
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xAD -> { // LDA abs
                a = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0xAE -> { // LDX abs
                x = readMem(readRomWordLsb(pc)); pc = (pc + 2) and 0xFFFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                4
            }
            0xB0 -> branch(cf != 0) // BCS
            0xB5 -> { // LDA zp,X
                a = readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0xB8 -> { vf = 0; 2 } // CLV
            0xBA -> { // TSX
                x = sp
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xBD -> { // LDA abs,X
                val base = readRomWordLsb(pc); pc = (pc + 2) and 0xFFFF
                val ea = (base + x) and 0xFFFF
                a = readMem(ea)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4 + (if ((base xor ea) > 255) 1 else 0)
            }
            0xC5 -> { // CMP zp
                val diff = a - readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0xC6 -> { // DEC zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) - 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xC9 -> { // CMP imm
                val diff = a - readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0xCA -> { // DEX
                x = (x - 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xD0 -> branch(zf == 0) // BNE
            0xD5 -> { // CMP zp,X
                val diff = a - readMem((readRom(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                4
            }
            0xD6 -> { // DEC zp,X
                val ea = (readRom(pc) + x) and 0xFF; pc = (pc + 1) and 0xFFFF
                val nv = (readMem(ea) - 1) and 0xFF
                writeMem(ea, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                6
            }
            0xE0 -> { // CPX imm
                val diff = x - readRom(pc); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0xE4 -> { // CPX zp
                val diff = x - readMem(readRom(pc)); pc = (pc + 1) and 0xFFFF
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0xE5 -> { // SBC zp
                sbc(readMem(readRom(pc))); pc = (pc + 1) and 0xFFFF
                3
            }
            0xE6 -> { // INC zp
                val zp = readRom(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) + 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xE8 -> { // INX
                x = (x + 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xE9 -> { // SBC imm
                sbc(readRom(pc)); pc = (pc + 1) and 0xFFFF
                2
            }
            0xEA -> 2 // NOP
            0xF0 -> branch(zf != 0) // BEQ
            0xF8 -> { df = 1; 2 } // SED
            else -> 2 // illegal / dummy
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        return if ((sysCtrl and IO_SYS_CTRL_LCD_ENBL) != 0) lcdRam.copyOf() else EMPTY_VRAM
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

    // --- Binary State Export / Import ("KTSPB2") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(2560)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(sp)
        w.putByte(a)
        w.putByte(x)
        w.putByte(y)
        w.putByte(getPs())

        w.putByte(roscEnbl)
        w.putByte(cpuEnbl)
        w.putByte(clk32kEnbl)

        w.putByte(pcfgPa)
        w.putByte(pdirPa)
        w.putByte(pullupPa)
        w.putByte(platchPa)

        w.putByte(lcdCfg)
        w.putByte(lcdBias)
        w.putByte(sysCtrl)
        w.putByte(intCfg)
        w.putByte(ireq)
        w.putInt(tc)
        w.putByte(tcPreset)
        w.putByte(prescalar)
        w.putByte(keyscanCtrl)

        w.putDouble(timerCounter)
        w.putDouble(t2HzCounter)
        w.putDouble(t128HzCounter)

        w.putInt(sndTcDiv)
        w.putDouble(sndClockDiv)
        w.putBool(sndEnable)

        w.putLong(instrCounter)
        w.putBytes(ram)
        w.putBytes(dataRam)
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
            val nY = r.getByte() and 0xFF
            val nPs = r.getByte() and 0xFF

            val nRosc = r.getByte() and 1
            val nCpu = r.getByte() and 1
            val nClk32k = r.getByte() and 1

            val nPcfg = r.getByte() and 0xFF
            val nPdir = r.getByte() and 0xFF
            val nPullup = r.getByte() and 0xFF
            val nPlatch = r.getByte() and 0xFF

            val nLcdCfg = r.getByte() and 0xFF
            val nLcdBias = r.getByte() and 0xFF
            val nSysCtrl = r.getByte() and 0xFF
            val nIntCfg = r.getByte() and 0xFF
            val nIreq = r.getByte() and 0xFF
            val nTc = r.getInt()
            val nTcPreset = r.getByte() and 0xFF
            val nPrescalar = r.getByte() and 0xFF
            val nKeyscan = r.getByte() and 0xFF

            val nTimerCounter = r.getDouble()
            val nT2Hz = r.getDouble()
            val nT128Hz = r.getDouble()

            val nSndTcDiv = r.getInt()
            val nSndClkDiv = r.getDouble()
            val nSndEn = r.getBool()

            val nInstr = r.getLong()
            val nRam = ByteArray(CPURAM_SIZE)
            val nDataRam = ByteArray(DATARAM_SIZE)
            val nLcdRam = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nDataRam) || !r.readBytesInto(nLcdRam)) return false

            pc = nPc
            sp = nSp
            a = nA
            x = nX
            y = nY
            setPs(nPs)

            roscEnbl = nRosc
            cpuEnbl = nCpu
            clk32kEnbl = nClk32k

            pcfgPa = nPcfg
            pdirPa = nPdir
            pullupPa = nPullup
            platchPa = nPlatch

            lcdCfg = nLcdCfg
            lcdBias = nLcdBias
            sysCtrl = nSysCtrl
            intCfg = nIntCfg
            ireq = nIreq
            tc = nTc
            tcPreset = nTcPreset
            prescalar = nPrescalar
            keyscanCtrl = nKeyscan

            timerCounter = nTimerCounter
            t2HzCounter = nT2Hz
            t128HzCounter = nT128Hz

            sndTcDiv = nSndTcDiv
            sndClockDiv = nSndClkDiv
            sndEnable = nSndEn

            instrCounter = nInstr
            System.arraycopy(nRam, 0, ram, 0, CPURAM_SIZE)
            System.arraycopy(nDataRam, 0, dataRam, 0, DATARAM_SIZE)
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
        private const val STATE_MAGIC = "KTSPB2"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val MCLOCK_DIV = 1
        private const val ADDRESS_SPACE_SIZE = 0x10000

        private const val SFR_OFFSET = 0x40
        private const val SFR_SIZE = 0x40
        private const val CPU_RAM_OFFSET = 0x80
        private const val CPURAM_SIZE = 0x80
        private const val DATARAM_OFFSET = 0x200
        private const val DATARAM_SIZE = 0x800
        private const val LCDRAM_OFFSET = 0x00
        private const val LCDRAM_SIZE = 0x40

        private const val VADDR_NMI = 0xFFFA
        private const val VADDR_RESET = 0xFFFC
        private const val VADDR_IRQ = 0xFFFE

        private const val IO_INT_CFG_T2HZ_INT = 0x01
        private const val IO_INT_CFG_T128HZ_INT = 0x02
        private const val IO_INT_CFG_POWERKEY_INT = 0x04
        private const val IO_INT_CFG_NORMALKEY_INT = 0x08
        private const val IO_INT_CFG_COUNTER_INT = 0x10
        private const val IO_INT_CFG_NMI_ENBL = 0x80

        private const val IO_SYS_CTRL_LCD_ENBL = 0x04
        private const val IO_SYS_CTRL_TIMER_ENBL = 0x10
        private const val IO_SYS_CTRL_32K_ENBL = 0x20
        private const val IO_SYS_CTRL_CPU_STOP = 0x40
        private const val IO_SYS_CTRL_ROSC_STOP = 0x80

        private const val SQUARENESS_FACTOR = 5.0
        private const val SOUND_CHANNEL = 0
        private val EMPTY_VRAM = ByteArray(0)

        internal const val PORT_PA = 0
        internal const val PORT_COUNT = 1
        internal const val PORT_RES = 1

        internal fun portId(name: String): Int = when (name) {
            "PA" -> PORT_PA
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): SPLB20Core {
            val nonCrystalMode = maskOptions.optInt("non_crystal_mode", 0)
            val pullupExtPa = (maskOptions.optJSONObject("port_pullup")?.optInt("PA", 0) ?: 0) and 0xFF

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

            return SPLB20Core(
                rom = romBytes,
                clockHz = clockHz,
                nonCrystalMode = nonCrystalMode,
                pullupExtPa = pullupExtPa,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnection = directConn
            )
        }
    }
}
