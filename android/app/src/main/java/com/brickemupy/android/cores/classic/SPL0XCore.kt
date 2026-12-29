package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Sunplus SPL02 / SPL03 (6502-derived) core
 * with SPL0Xsound 4-channel (ToneA, ToneB, Noise, Speech DAC) synthesis
 * (Apollo 126-in-1 B0202, Apollo 18-in-1 B0302, etc.).
 */
class SPL0XCore internal constructor(
    private val variant: Variant,
    private val rom: ByteArray,
    override val clockHz: Long,
    nonCrystalDiv: Int,
    pullupExt: IntArray,
    portPkey: IntArray,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnection: DirectConnectionBinding?
) : KotlinClassicCore {

    enum class Variant { SPL02, SPL03 }

    internal data class DirectConnectionBinding(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size
    private val romMask = if (romSize > 0 && (romSize and (romSize - 1)) == 0) romSize - 1 else 0

    private val cpuRamSize = if (variant == Variant.SPL03) SPL03_CPURAM_SIZE else SPL02_CPURAM_SIZE
    private val hasToneB = variant == Variant.SPL02

    // Memory
    private val ram = ByteArray(cpuRamSize)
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
    private var roscEnbl = 1
    private var clk32kEnbl = 1
    private var romBank = 0
    private var prescalar = 1

    // Ports (PA=0, PB=1)
    private val pullupExt = pullupExt.copyOf(PORT_COUNT)
    private val portPkey = portPkey.copyOf(PORT_COUNT)
    private val pdir = IntArray(PORT_COUNT)
    private val platch = IntArray(PORT_COUNT)
    private val portInput0 = IntArray(PORT_COUNT)
    private val portInput1 = IntArray(PORT_COUNT)

    // SFRs
    private var ioCtrl = 0
    private var intCfg = 0
    private var ireq = 0
    private var sysCtrl = 0
    private var speechCtrl = 0
    private var speechData = 0
    private var toneACtrl1 = 0
    private var toneACtrl2 = 0
    private var toneBCtrl1 = 0
    private var toneBCtrl2 = 0
    private var noiseCtrl1 = 0
    private var noiseCtrl2 = 0

    // Timers
    private val subClockDiv: Double = if (nonCrystalDiv == 0) {
        clockHz.toDouble() / SUB_CLOCK.toDouble()
    } else {
        nonCrystalDiv.toDouble()
    }
    private val t2HzStep = subClockDiv * (SUB_CLOCK / 2).toDouble()
    private val t256HzStep = subClockDiv * (SUB_CLOCK / 256).toDouble()
    private var t2HzCounter = 0.0
    private var t256HzCounter = 0.0

    // Sound (SPL0Xsound)
    private val sndFreqFactor = clockHz.toDouble() / subClockDiv / SUB_CLOCK.toDouble()
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)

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

    private fun getPc(): Int {
        return if (pc > 0xFFF) {
            (pc % ADDRESS_SPACE_SIZE) + (romBank shl 12)
        } else {
            pc
        }
    }

    private fun goVector(addr: Int) {
        pc = readRomWordLsb(addr + (romBank shl 12))
    }

    // --- Reset ---

    private fun internalReset() {
        t2HzCounter = 0.0
        t256HzCounter = 0.0

        pc = 0
        sp = 0
        a = 0
        x = 0

        setPs(0x04)

        cpuEnbl = 1
        roscEnbl = 1
        clk32kEnbl = 1

        ram.fill(0)
        lcdRam.fill(0)

        romBank = 0

        pdir.fill(0)
        platch.fill(0)

        ioCtrl = 0
        intCfg = 0
        ireq = 0
        sysCtrl = 0
        prescalar = 1
        speechCtrl = 0
        speechData = 0
        toneACtrl1 = 0
        toneACtrl2 = 0
        toneBCtrl1 = 0
        toneBCtrl2 = 0
        noiseCtrl1 = 0
        noiseCtrl2 = 0

        goVector(VADDR_RESET)
    }

    override fun reset() {
        internalReset()
        instrCounter = 0L
        cycleCarry = 0.0
        matrixInput.clearPressed()
        audioQueue.clear()
    }

    // --- Sound (SPL0Xsound) ---

    private fun soundSetToneA(ctrl1: Int, ctrl2: Int) {
        val vol = (ctrl2 ushr 6).toDouble() / 3.0
        val freq32 = (((ctrl2 and 0x3) shl 8) or ctrl1) shl 1
        if (vol > 0.0 && freq32 > 0) {
            audioQueue.emitTone(CHANNEL_TONEA, sndFreqFactor * freq32.toDouble(), vol, totalCycles)
        } else {
            audioQueue.emitStop(CHANNEL_TONEA, totalCycles)
        }
    }

    private fun soundSetToneB(ctrl1: Int, ctrl2: Int) {
        val vol = (ctrl2 ushr 6).toDouble() / 3.0
        val freq32 = (((ctrl2 and 0x3) shl 8) or ctrl1) shl 1
        if (vol > 0.0 && freq32 > 0) {
            audioQueue.emitTone(CHANNEL_TONEB, sndFreqFactor * freq32.toDouble(), vol, totalCycles)
        } else {
            audioQueue.emitStop(CHANNEL_TONEB, totalCycles)
        }
    }

    private fun soundSetNoise(ctrl1: Int, ctrl2: Int) {
        val vol = (ctrl2 ushr 4).toDouble() / 15.0
        val freq32 = (16 - (ctrl1 and 0xF)) shl 7
        if (vol > 0.0 && freq32 > 0) {
            audioQueue.emitTone(CHANNEL_NOISE, sndFreqFactor * freq32.toDouble(), vol, totalCycles, noise = true)
        } else {
            audioQueue.emitStop(CHANNEL_NOISE, totalCycles)
        }
    }

    private fun soundSetSpeech(ctrl: Int, data: Int) {
        var amplitude = ((data and 0x3F).toDouble() / 63.0) * (1 - ((data ushr 6) and 0x02)).toDouble()
        if ((data and 0x80) != 0) {
            amplitude = 0.0
        }
        if (data == 0 || (ctrl and IO_SPEECH_CTRL_ENBL) == 0) {
            audioQueue.emitStop(CHANNEL_SPEECH, totalCycles)
        } else {
            audioQueue.emitTone(CHANNEL_SPEECH, 0.0, amplitude, totalCycles)
        }
    }

    // --- Ports & Inputs ---

    private fun portRead(port: Int): Int {
        val dir = pdir[port]
        return (((dir.inv() and platch[port]) or
            (dir and (portInput0[port].inv() and (portInput1[port] or pullupExt[port])))) and 0xFF)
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
            if (level == 0) {
                internalReset()
            }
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
        if ((prevPort and portPkey[port]) < (portRead(port) and portPkey[port])) {
            if ((intCfg and IO_INT_CFG_POWERKEY_INT) != 0) {
                ireq = ireq or IO_INT_CFG_POWERKEY_INT
                nmi()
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
            0xC0 -> ioCtrl
            0xC1 -> portRead(PORT_PA)
            0xC3 -> portRead(PORT_PB)
            0xC4, 0xC6 -> 0
            0xC8, 0xCA -> 0
            0xCC, 0xCE -> 0
            0xD0 -> sysCtrl
            0xD2 -> {
                val buf = ireq or (intCfg and 0x80)
                ireq = 0
                buf
            }
            0xD4 -> speechCtrl
            0xD5 -> ((totalCycles.toLong() ushr 3) and 0x1L).toInt()
            0xD7 -> romBank
            else -> 0
        }
    }

    private fun writeIo(addr: Int, value: Int) {
        val v = value and 0xFF
        when (addr) {
            0xC0 -> { // IO_Ctrl
                if ((v and IO_CTRL_ALDIR) != 0) pdir[PORT_PA] = pdir[PORT_PA] or 0x0F
                if ((v and IO_CTRL_AHDIR) != 0) pdir[PORT_PA] = pdir[PORT_PA] or 0xF0
                if ((v and IO_CTRL_BDIR) != 0) pdir[PORT_PB] = pdir[PORT_PB] or 0x03
                roscEnbl = if (((ioCtrl or v.inv()) and IO_CTRL_ROSC) != 0) 1 else 0
                prescalar = if ((v and IO_CTRL_CPU_CLOCK) != 0) 8 else 1
                ioCtrl = v
                notifyPortOutput(PORT_PA)
                notifyPortOutput(PORT_PB)
            }
            0xC1 -> {
                platch[PORT_PA] = v
                notifyPortOutput(PORT_PA)
            }
            0xC3 -> {
                platch[PORT_PB] = v
                notifyPortOutput(PORT_PB)
            }
            0xC4 -> {
                toneACtrl1 = v
                soundSetToneA(toneACtrl1, toneACtrl2)
            }
            0xC6 -> {
                toneACtrl2 = v
                soundSetToneA(toneACtrl1, toneACtrl2)
            }
            0xC8 -> if (hasToneB) {
                toneBCtrl1 = v
                soundSetToneB(toneBCtrl1, toneBCtrl2)
            }
            0xCA -> if (hasToneB) {
                toneBCtrl2 = v
                soundSetToneB(toneBCtrl1, toneBCtrl2)
            }
            0xCC -> {
                noiseCtrl1 = v
                soundSetNoise(noiseCtrl1, noiseCtrl2)
            }
            0xCE -> {
                noiseCtrl2 = v
                soundSetNoise(noiseCtrl1, noiseCtrl2)
            }
            0xD0 -> { // System_Ctrl
                roscEnbl = if (((sysCtrl or v.inv()) and IO_SYS_CTRL_ROSC_STOP) != 0) 1 else 0
                cpuEnbl = if (((sysCtrl or v.inv()) and IO_SYS_CTRL_CPU_STOP) != 0) 1 else 0
                sysCtrl = v
            }
            0xD2 -> intCfg = v
            0xD4 -> {
                speechCtrl = v
                soundSetSpeech(speechCtrl, speechData)
            }
            0xD5 -> {
                speechData = v
                soundSetSpeech(speechCtrl, speechData)
            }
            0xD7 -> romBank = v
        }
    }

    // --- Memory Access ---

    private fun writeMem(addr: Int, value: Int) {
        val v = value and 0xFF
        when {
            addr in LCDRAM_OFFSET until (LCDRAM_OFFSET + LCDRAM_SIZE) -> {
                lcdRam[addr - LCDRAM_OFFSET] = v.toByte()
            }
            addr in CPU_RAM_OFFSET until (CPU_RAM_OFFSET + cpuRamSize) -> {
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
            addr in CPU_RAM_OFFSET until (CPU_RAM_OFFSET + cpuRamSize) -> {
                ram[addr - CPU_RAM_OFFSET].toInt() and 0xFF
            }
            addr in SFR_OFFSET until (SFR_OFFSET + SFR_SIZE) -> {
                readIo(addr)
            }
            else -> {
                val romAddr = if (addr >= 0x1000) {
                    (addr % ADDRESS_SPACE_SIZE) + (romBank shl 12)
                } else {
                    addr
                }
                readRom(romAddr)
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
            } else {
                cpuEnbl = 1
                roscEnbl = 1
                goVector(VADDR_RESET)
            }
        }
    }

    private fun timersClock(execCycles: Double) {
        t2HzCounter -= execCycles
        while (t2HzCounter <= 0.0) {
            t2HzCounter += t2HzStep
            if ((intCfg and IO_INT_CFG_T2HZ_INT) != 0) {
                ireq = ireq or IO_INT_CFG_T2HZ_INT
                nmi()
            }
        }

        t256HzCounter -= execCycles
        while (t256HzCounter <= 0.0) {
            t256HzCounter += t256HzStep
            if ((intCfg and IO_INT_CFG_T256HZ_INT) != 0) {
                ireq = ireq or IO_INT_CFG_T256HZ_INT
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
                    val addr = getPc()
                    val op = readRom(addr)
                    execCycles = executeOpcode(op, addr).toDouble()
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

    private fun branch(cond: Boolean, rel: Int): Int {
        if (cond) {
            val prevPc = pc
            pc = (pc + rel - ((rel and 0x80) shl 1)) and 0xFFFF
            return 3 + (if ((pc xor prevPc) > 255) 1 else 0)
        }
        return 2
    }

    private fun executeOpcode(op: Int, addr: Int): Int {
        return when (op) {
            0x00 -> { // BRK
                pc += 1
                bf = 1
                pc = (pc + 1) and 0xFFFF
                irq()
                7
            }
            0x05 -> { // ORA zp
                val zp = readRom(addr + 1); pc += 2
                a = a or readMem(zp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x08 -> { // PHP
                pc += 1
                writeMem(sp, getPs())
                sp = (sp - 1) and 0xFF
                3
            }
            0x09 -> { // ORA imm
                val imm = readRom(addr + 1); pc += 2
                a = a or imm
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x10 -> { // BPL
                val rel = readRom(addr + 1); pc += 2
                branch(nf == 0, rel)
            }
            0x18 -> { pc += 1; cf = 0; 2 } // CLC
            0x20 -> { // JSR abs
                val lo = readRom(addr + 1)
                val hi = readRom(addr + 2)
                pc += 3
                val ret = (pc - 1) and 0xFFFF
                writeMem(sp, (ret ushr 8) and 0xFF)
                sp = (sp - 1) and 0xFF
                writeMem(sp, ret and 0xFF)
                sp = (sp - 1) and 0xFF
                pc = lo or (hi shl 8)
                6
            }
            0x24 -> { // BIT zp
                val zp = readRom(addr + 1); pc += 2
                val m = readMem(zp)
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                3
            }
            0x25 -> { // AND zp
                val zp = readRom(addr + 1); pc += 2
                a = a and readMem(zp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x26 -> { // ROL zp
                val zp = readRom(addr + 1); pc += 2
                val nv = (readMem(zp) shl 1) or cf
                writeMem(zp, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if ((nv and 0xFF) == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                5
            }
            0x28 -> { // PLP
                pc += 1
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                4
            }
            0x29 -> { // AND imm
                val imm = readRom(addr + 1); pc += 2
                a = a and imm
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x2A -> { // ROL A
                pc += 1
                val nv = (a shl 1) or cf
                a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0
                zf = if (a == 0) 1 else 0
                cf = if (nv > 0xFF) 1 else 0
                2
            }
            0x2C -> { // BIT abs
                val ea = readRom(addr + 1) or (readRom(addr + 2) shl 8); pc += 3
                val m = readMem(ea)
                nf = m ushr 7
                vf = if ((m and 0x40) != 0) 1 else 0
                zf = if ((a and m) == 0) 1 else 0
                4
            }
            0x30 -> { // BMI
                val rel = readRom(addr + 1); pc += 2
                branch(nf != 0, rel)
            }
            0x38 -> { pc += 1; cf = 1; 2 } // SEC
            0x40 -> { // RTI
                pc += 1
                sp = (sp + 1) and 0xFF
                setPs(readMem(sp))
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = pc or (readMem(sp) shl 8)
                6
            }
            0x45 -> { // EOR zp
                val zp = readRom(addr + 1); pc += 2
                a = a xor readMem(zp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0x48 -> { // PHA
                pc += 1
                writeMem(sp, a)
                sp = (sp - 1) and 0xFF
                3
            }
            0x49 -> { // EOR imm
                val imm = readRom(addr + 1); pc += 2
                a = a xor imm
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x4C -> { // JMP abs
                val ea = readRom(addr + 1) or (readRom(addr + 2) shl 8)
                pc = ea
                3
            }
            0x50 -> { // BVC
                val rel = readRom(addr + 1); pc += 2
                branch(vf == 0, rel)
            }
            0x55 -> { // EOR zp,X
                val zp = readRom(addr + 1); pc += 2
                a = a xor readMem((zp + x) and 0xFF)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x58 -> { pc += 1; ifFlag = 0; 2 } // CLI
            0x60 -> { // RTS
                pc += 1
                sp = (sp + 1) and 0xFF
                pc = readMem(sp)
                sp = (sp + 1) and 0xFF
                pc = ((pc or (readMem(sp) shl 8)) + 1) and 0xFFFF
                6
            }
            0x65 -> { // ADC zp
                val zp = readRom(addr + 1); pc += 2
                adc(readMem(zp))
                3
            }
            0x66 -> { // ROR zp
                val zp = readRom(addr + 1); pc += 2
                val prev = readMem(zp)
                writeMem(zp, (prev ushr 1) or (cf shl 7))
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                5
            }
            0x68 -> { // PLA
                pc += 1
                sp = (sp + 1) and 0xFF
                a = readMem(sp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0x69 -> { // ADC imm
                val imm = readRom(addr + 1); pc += 2
                adc(imm)
                2
            }
            0x6A -> { // ROR A
                pc += 1
                val prev = a
                a = (prev ushr 1) or (cf shl 7)
                nf = cf
                zf = if (((prev and 0xFE) or cf) == 0) 1 else 0
                cf = prev and 1
                2
            }
            0x6C -> { // JMP ind
                val ptr = readRom(addr + 1) or (readRom(addr + 2) shl 8)
                pc = readMem(ptr) or (readMem((ptr + 1) and 0xFFFF) shl 8)
                6
            }
            0x70 -> { // BVS
                val rel = readRom(addr + 1); pc += 2
                branch(vf != 0, rel)
            }
            0x78 -> { pc += 1; ifFlag = 1; 2 } // SEI
            0x81 -> { // STA (zp,X)
                val zp = readRom(addr + 1); pc += 2
                val ea = readMem((zp + x) and 0xFF) or (readMem((zp + x + 1) and 0xFF) shl 8)
                writeMem(ea, a)
                6
            }
            0x85 -> { // STA zp
                val zp = readRom(addr + 1); pc += 2
                writeMem(zp, a)
                3
            }
            0x86 -> { // STX zp
                val zp = readRom(addr + 1); pc += 2
                writeMem(zp, x)
                3
            }
            0x8A -> { // TXA
                pc += 1
                a = x
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0x8E -> { // STX abs
                val ea = readRom(addr + 1) or (readRom(addr + 2) shl 8); pc += 3
                writeMem(ea, x)
                4
            }
            0x90 -> { // BCC
                val rel = readRom(addr + 1); pc += 2
                branch(cf == 0, rel)
            }
            0x95 -> { // STA zp,X
                val zp = readRom(addr + 1); pc += 2
                writeMem((zp + x) and 0xFF, a)
                4
            }
            0x9A -> { pc += 1; sp = x; 2 } // TXS
            0xA1 -> { // LDA (zp,X)
                val zp = readRom(addr + 1); pc += 2
                val ea = readMem((zp + x) and 0xFF) or (readMem((zp + x + 1) and 0xFF) shl 8)
                a = readMem(ea)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                6
            }
            0xA2 -> { // LDX imm
                val imm = readRom(addr + 1); pc += 2
                x = imm
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xA5 -> { // LDA zp
                val zp = readRom(addr + 1); pc += 2
                a = readMem(zp)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                3
            }
            0xA6 -> { // LDX zp
                val zp = readRom(addr + 1); pc += 2
                x = readMem(zp)
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                3
            }
            0xA9 -> { // LDA imm
                val imm = readRom(addr + 1); pc += 2
                a = imm
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                2
            }
            0xAA -> { // TAX
                pc += 1
                x = a
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xAD -> { // LDA abs
                val ea = readRom(addr + 1) or (readRom(addr + 2) shl 8); pc += 3
                a = readMem(ea)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0xAE -> { // LDX abs
                val ea = readRom(addr + 1) or (readRom(addr + 2) shl 8); pc += 3
                x = readMem(ea)
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                4
            }
            0xB0 -> { // BCS
                val rel = readRom(addr + 1); pc += 2
                branch(cf != 0, rel)
            }
            0xB5 -> { // LDA zp,X
                val zp = readRom(addr + 1); pc += 2
                a = readMem((zp + x) and 0xFF)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4
            }
            0xB8 -> { pc += 1; vf = 0; 2 } // CLV
            0xBA -> { // TSX
                pc += 1
                x = sp
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xBD -> { // LDA abs,X
                val base = readRom(addr + 1) or (readRom(addr + 2) shl 8); pc += 3
                val ea = (base + x) and 0xFFFF
                a = readMem(ea)
                nf = a ushr 7; zf = if (a == 0) 1 else 0
                4 + (if ((pc xor ea) > 255) 1 else 0)
            }
            0xC5 -> { // CMP zp
                val zp = readRom(addr + 1); pc += 2
                val diff = a - readMem(zp)
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0xC6 -> { // DEC zp
                val zp = readRom(addr + 1); pc += 2
                val nv = (readMem(zp) - 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xC9 -> { // CMP imm
                val imm = readRom(addr + 1); pc += 2
                val diff = a - imm
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0xCA -> { // DEX
                pc += 1
                x = (x - 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xD0 -> { // BNE
                val rel = readRom(addr + 1); pc += 2
                branch(zf == 0, rel)
            }
            0xD5 -> { // CMP zp,X
                val zp = readRom(addr + 1); pc += 2
                val diff = a - readMem((zp + x) and 0xFF)
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                4
            }
            0xD6 -> { // DEC zp,X
                val zp = readRom(addr + 1); pc += 2
                val ea = (zp + x) and 0xFF
                val nv = (readMem(ea) - 1) and 0xFF
                writeMem(ea, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                6
            }
            0xE0 -> { // CPX imm
                val imm = readRom(addr + 1); pc += 2
                val diff = x - imm
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                2
            }
            0xE4 -> { // CPX zp
                val zp = readRom(addr + 1); pc += 2
                val diff = x - readMem(zp)
                nf = (diff ushr 7) and 1; zf = if (diff == 0) 1 else 0; cf = if (diff >= 0) 1 else 0
                3
            }
            0xE5 -> { // SBC zp
                val zp = readRom(addr + 1); pc += 2
                sbc(readMem(zp))
                3
            }
            0xE6 -> { // INC zp
                val zp = readRom(addr + 1); pc += 2
                val nv = (readMem(zp) + 1) and 0xFF
                writeMem(zp, nv)
                nf = nv ushr 7; zf = if (nv == 0) 1 else 0
                5
            }
            0xE8 -> { // INX
                pc += 1
                x = (x + 1) and 0xFF
                nf = x ushr 7; zf = if (x == 0) 1 else 0
                2
            }
            0xE9 -> { // SBC imm
                val imm = readRom(addr + 1); pc += 2
                sbc(imm)
                2
            }
            0xEA -> { pc += 1; 2 } // NOP
            0xF0 -> { // BEQ
                val rel = readRom(addr + 1); pc += 2
                branch(zf != 0, rel)
            }
            0xF8 -> { pc += 1; df = 1; 2 } // SED
            else -> { pc += 1; 2 } // illegal / dummy
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray = lcdRam.copyOf()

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

    // --- Binary State Export / Import ("KTSPL0") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(512)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)
        w.putByte(variant.ordinal)

        w.putInt(pc)
        w.putByte(sp)
        w.putByte(a)
        w.putByte(x)
        w.putByte(getPs())

        w.putByte(cpuEnbl)
        w.putByte(roscEnbl)
        w.putByte(clk32kEnbl)
        w.putByte(romBank)
        w.putByte(prescalar)

        w.putIntArray(pdir)
        w.putIntArray(platch)
        w.putByte(ioCtrl)
        w.putByte(intCfg)
        w.putByte(ireq)
        w.putByte(sysCtrl)
        w.putByte(speechCtrl)
        w.putByte(speechData)
        w.putByte(toneACtrl1)
        w.putByte(toneACtrl2)
        w.putByte(toneBCtrl1)
        w.putByte(toneBCtrl2)
        w.putByte(noiseCtrl1)
        w.putByte(noiseCtrl2)

        w.putDouble(t2HzCounter)
        w.putDouble(t256HzCounter)
        w.putLong(instrCounter)
        w.putDouble(totalCycles)

        w.putBytes(ram)
        w.putBytes(lcdRam)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false
            if (r.getByte() != variant.ordinal) return false

            val nPc = r.getInt() and 0xFFFF
            val nSp = r.getByte() and 0xFF
            val nA = r.getByte() and 0xFF
            val nX = r.getByte() and 0xFF
            val nPs = r.getByte() and 0xFF

            val nCpuEnbl = r.getByte() and 1
            val nRoscEnbl = r.getByte() and 1
            val nClk32k = r.getByte() and 1
            val nRomBank = r.getByte() and 0xFF
            val nPrescalar = r.getByte() and 0xFF

            val nPdir = IntArray(PORT_COUNT)
            val nPlatch = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPdir) || !r.readIntArrayInto(nPlatch)) return false

            val nIoCtrl = r.getByte() and 0xFF
            val nIntCfg = r.getByte() and 0xFF
            val nIreq = r.getByte() and 0xFF
            val nSysCtrl = r.getByte() and 0xFF
            val nSpeechCtrl = r.getByte() and 0xFF
            val nSpeechData = r.getByte() and 0xFF
            val nToneA1 = r.getByte() and 0xFF
            val nToneA2 = r.getByte() and 0xFF
            val nToneB1 = r.getByte() and 0xFF
            val nToneB2 = r.getByte() and 0xFF
            val nNoise1 = r.getByte() and 0xFF
            val nNoise2 = r.getByte() and 0xFF

            val nT2Hz = r.getDouble()
            val nT256Hz = r.getDouble()
            val nInstr = r.getLong()
            val nTotalCycles = r.getDouble()

            val nRam = ByteArray(cpuRamSize)
            val nLcdRam = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nLcdRam)) return false

            pc = nPc
            sp = nSp
            a = nA
            x = nX
            setPs(nPs)

            cpuEnbl = nCpuEnbl
            roscEnbl = nRoscEnbl
            clk32kEnbl = nClk32k
            romBank = nRomBank
            prescalar = nPrescalar

            for (i in 0 until PORT_COUNT) {
                pdir[i] = nPdir[i] and 0xFF
                platch[i] = nPlatch[i] and 0xFF
            }
            ioCtrl = nIoCtrl
            intCfg = nIntCfg
            ireq = nIreq
            sysCtrl = nSysCtrl
            speechCtrl = nSpeechCtrl
            speechData = nSpeechData
            toneACtrl1 = nToneA1
            toneACtrl2 = nToneA2
            toneBCtrl1 = nToneB1
            toneBCtrl2 = nToneB2
            noiseCtrl1 = nNoise1
            noiseCtrl2 = nNoise2

            t2HzCounter = nT2Hz
            t256HzCounter = nT256Hz
            instrCounter = nInstr
            totalCycles = nTotalCycles

            System.arraycopy(nRam, 0, ram, 0, cpuRamSize)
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
        private const val STATE_MAGIC = "KTSPL0"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val MCLOCK_DIV = 1
        private const val ADDRESS_SPACE_SIZE = 0x2000

        private const val SFR_OFFSET = 0xC0
        private const val SFR_SIZE = 0x40
        private const val CPU_RAM_OFFSET = 0x30
        private const val SPL02_CPURAM_SIZE = 0x90
        private const val SPL03_CPURAM_SIZE = 0x50
        private const val LCDRAM_OFFSET = 0x00
        private const val LCDRAM_SIZE = 0x30

        private const val VADDR_NMI = 0x1FFA
        private const val VADDR_RESET = 0x1FFC
        private const val VADDR_IRQ = 0x1FFE

        private const val IO_CTRL_ALDIR = 0x01
        private const val IO_CTRL_AHDIR = 0x02
        private const val IO_CTRL_BDIR = 0x04
        private const val IO_CTRL_ROSC = 0x10
        private const val IO_CTRL_CPU_CLOCK = 0x20

        private const val IO_INT_CFG_T2HZ_INT = 0x01
        private const val IO_INT_CFG_T256HZ_INT = 0x02
        private const val IO_INT_CFG_POWERKEY_INT = 0x04
        private const val IO_INT_CFG_NMI_ENBL = 0x80

        private const val IO_SYS_CTRL_32K_ENBL = 0x20
        private const val IO_SYS_CTRL_CPU_STOP = 0x40
        private const val IO_SYS_CTRL_ROSC_STOP = 0x80

        private const val IO_SPEECH_CTRL_ENBL = 0x01

        private const val CHANNEL_TONEA = 0
        private const val CHANNEL_TONEB = 1
        private const val CHANNEL_NOISE = 2
        private const val CHANNEL_SPEECH = 3

        internal const val PORT_PA = 0
        internal const val PORT_PB = 1
        internal const val PORT_COUNT = 2
        internal const val PORT_RES = 2

        internal fun portId(name: String): Int = when (name) {
            "PA" -> PORT_PA
            "PB" -> PORT_PB
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            variant: String,
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): SPL0XCore {
            val v = if (variant.equals("SPL03", ignoreCase = true)) Variant.SPL03 else Variant.SPL02
            return fromConfig(v, clockHz, romBytes, maskOptions, peripherals)
        }

        fun fromConfig(
            variant: Variant,
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): SPL0XCore {
            val pullupExt = intArrayOf(0, 0)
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

            val portPkey = intArrayOf(1, 0)
            maskOptions.optJSONObject("port_pkey")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val p = portId(k)
                    if (p in 0 until PORT_COUNT) {
                        portPkey[p] = obj.optInt(k, 0) and 0xFF
                    }
                }
            }

            val nonCrystalDiv = maskOptions.optInt("non_crystal_div", 0)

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

            return SPL0XCore(
                variant = variant,
                rom = romBytes,
                clockHz = clockHz,
                nonCrystalDiv = nonCrystalDiv,
                pullupExt = pullupExt,
                portPkey = portPkey,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnection = directConn
            )
        }
    }
}
