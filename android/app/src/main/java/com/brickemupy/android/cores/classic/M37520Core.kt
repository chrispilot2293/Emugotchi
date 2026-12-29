package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Mitsubishi M37520 (740 family) core
 * with PinTogglingSound (Pocket Pikachu).
 */
class M37520Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    pullupExt: IntArray,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnections: List<DirectConnectionBinding> = emptyList(),
    private val svgOutputs: List<SvgOutputBinding> = emptyList()
) : KotlinClassicCore {

    internal data class DirectConnectionBinding(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    internal data class SvgOutputBinding(
        val elementId: String,
        val port: Int,
        val mask: Int,
        val activeLevel: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size
    private val romMask = if (romSize > 0 && (romSize and (romSize - 1)) == 0) romSize - 1 else 0
    private val romOffset = ADDRESS_SPACE_SIZE - romSize

    // Memory
    private val ram = ByteArray(RAM_SIZE)
    private val lcdRam = ByteArray(LCDRAM_SIZE)
    private var lcdRamOffset = LCDRAM_OFFSET_B3

    // CPU registers
    private var pc = 0
    private var a = 0
    private var x = 0
    private var y = 0
    private var sp = 0
    private var spp = 0x100

    // Processor status flags
    private var nf = 0
    private var vf = 0
    private var tf = 0
    private var bf = 0
    private var df = 0
    private var ifFlag = 0
    private var zf = 0
    private var cf = 0

    // Power state
    private var nWait = 1
    private var nStop = 1

    // Ports (P0..P4)
    private val pullupExt = pullupExt.copyOf(PORT_COUNT)
    private val pdir = IntArray(PORT_COUNT)
    private val pullup = IntArray(PORT_COUNT)
    private val platch = IntArray(PORT_COUNT)
    private val portInput0 = IntArray(PORT_COUNT)
    private val portInput1 = IntArray(PORT_COUNT)

    // Timers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private val subTimersClockDiv = subClockDiv * 32.0
    private var cpuClockDiv = 2.0
    private var mainTimersClockDiv = 1.0

    private var timerXCounter = 0.0
    private var timerYCounter = 0.0
    private var timer1Counter = 0.0
    private var timer2Counter = 0.0
    private var timer3Counter = 0.0

    private var tx = 0xFFFF
    private var txLatch = 0xFFFF
    private var ty = 0xFFFF
    private var tyLatch = 0xFFFF
    private var t1 = 0xFF
    private var t1Latch = 0xFF
    private var t2 = 0x01
    private var t2Latch = 0x01
    private var t3 = 0xFF
    private var t3Latch = 0xFF

    private var txm = 0
    private var tym = 0
    private var t123m = 0

    // Misc SFRs
    private var lc = 0
    private var lm = 0
    private var intEdge = 0
    private var cpum = 0
    private var ireq1 = 0
    private var ireq2 = 0
    private var icon1 = 0
    private var icon2 = 0

    // Sound (PinTogglingSound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)

    // Execution counters
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Peripherals
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }
    private val svgOutputStates = HashMap<String, Boolean>(svgOutputs.size)

    init {
        reset()
    }

    private fun readRomByte(addr: Int): Int {
        if (romSize == 0) return 0
        return if (romMask != 0) {
            rom[addr and romMask].toInt() and 0xFF
        } else {
            val idx = addr % romSize
            rom[if (idx < 0) idx + romSize else idx].toInt() and 0xFF
        }
    }

    private fun readRomWordLsb(addr: Int): Int {
        return readRomByte(addr) or (readRomByte(addr + 1) shl 8)
    }

    override fun reset() {
        pc = 0
        a = 0
        x = 0
        y = 0
        setPs(0x04)

        sp = 0
        spp = 0x100

        nWait = 1
        nStop = 1

        ram.fill(0)
        lcdRam.fill(0)
        lcdRamOffset = LCDRAM_OFFSET_B3

        pdir.fill(0)
        pullup.fill(0)
        platch.fill(0)

        tx = 0xFFFF; txLatch = 0xFFFF
        ty = 0xFFFF; tyLatch = 0xFFFF
        t1 = 0xFF; t1Latch = 0xFF
        t2 = 0x01; t2Latch = 0x01
        t3 = 0xFF; t3Latch = 0xFF

        txm = 0
        tym = 0
        t123m = 0

        timerXCounter = 0.0
        timerYCounter = 0.0
        timer1Counter = 0.0
        timer2Counter = 0.0
        timer3Counter = 0.0

        lc = 0
        intEdge = 0
        ireq1 = 0
        ireq2 = 0
        icon1 = 0
        icon2 = 0

        setIoLm(0x00)
        setIoCpum(0x4C)

        audioQueue.clear()
        cycleCarry = 0.0

        goVector(VADDR_RESET)
    }

    private fun goVector(addr: Int) {
        val vectorAddr = (ADDRESS_SPACE_SIZE - addr) - romOffset
        pc = readRomWordLsb(vectorAddr) and 0xFFFF
    }

    // --- Sound (PinTogglingSound) ---

    private fun soundToggle(halfWave1: Boolean, halfWave2: Boolean) {
        if (halfWave1 != halfWave2) {
            val amp = (if (halfWave1) 1.0 else 0.0) + (if (halfWave2) -1.0 else 0.0)
            audioQueue.emitTone(SND_CHANNEL, 0.0, amp, totalCycles)
        } else {
            audioQueue.emitStop(SND_CHANNEL, totalCycles)
        }
    }

    // --- Ports & Inputs ---

    private fun portRead(port: Int): Int {
        val dir = pdir[port]
        return ((dir and platch[port]) or
            (dir.inv() and (portInput0[port].inv() and (portInput1[port] or pullup[port] or pullupExt[port])))) and 0xFF
    }

    private fun emitPortChanged(port: Int) {
        val value = portRead(port)
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(port, value)
        }
        if (directConnections.isNotEmpty()) {
            for (i in directConnections.indices) {
                val dc = directConnections[i]
                if (dc.outputPort == port) {
                    pinHandler(dc.inputPort, dc.inputMask, if ((value and dc.outputMask) != 0) 1 else 0)
                }
            }
        }
        if (svgOutputs.isNotEmpty()) {
            for (i in svgOutputs.indices) {
                val so = svgOutputs[i]
                if (so.port == port) {
                    svgOutputStates[so.elementId] = ((value and so.mask) != 0) == (so.activeLevel != 0)
                }
            }
        }
    }

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port == PORT_RES) {
            if (level == 0) {
                reset()
            }
            return
        }
        if (port !in 0 until PORT_COUNT) return

        val prevPort = portRead(port)
        portInput0[port] = portInput0[port] and mask.inv()
        portInput1[port] = portInput1[port] and mask.inv()
        if (level >= 0) {
            if (level != 0) {
                portInput1[port] = portInput1[port] or mask
            } else {
                portInput0[port] = portInput0[port] or mask
            }
        }
        if (prevPort != portRead(port)) {
            if (port == PORT_P2 && level == 0) {
                ireq2 = ireq2 or IO_IREQ2_KEYON
            } else if (port == PORT_P4) {
                val int0Edge = if ((intEdge and IO_INTEDGE_INT0) != 0) 1 else 0
                val int1Edge = if ((intEdge and IO_INTEDGE_INT1) != 0) 1 else 0
                if ((mask and 0x01) != 0 && level == int0Edge) {
                    ireq1 = ireq1 or IO_IREQ1_INT0
                } else if ((mask and 0x02) != 0 && level == int1Edge) {
                    ireq1 = ireq1 or IO_IREQ1_INT1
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

    fun getSvgOutputStates(): Map<String, Boolean> = svgOutputStates.toMap()

    // --- Memory & I/O Registers ---

    private fun setIoLm(value: Int) {
        lm = value
        lcdRamOffset = if ((value and IO_LM_PAGE0) != 0) LCDRAM_OFFSET_B0 else LCDRAM_OFFSET_B3
    }

    private fun setIoCpum(value: Int) {
        cpum = value
        if ((value and IO_CPUM_CLKLOW) != 0) {
            cpuClockDiv = subClockDiv * 2.0
            mainTimersClockDiv = subClockDiv
        } else {
            cpuClockDiv = if ((value and IO_CPUM_MAINDIV8) != 0) 8.0 else 2.0
            mainTimersClockDiv = 1.0
        }
        spp = if ((value and IO_CPUM_SPAGE1) != 0) 0x100 else 0
    }

    private fun writeMem(addr: Int, rawValue: Int) {
        val v = rawValue and 0xFF
        when {
            addr >= lcdRamOffset && addr < lcdRamOffset + LCDRAM_SIZE ->
                lcdRam[addr - lcdRamOffset] = v.toByte()
            addr >= RAM_OFFSET && addr < RAM_OFFSET + RAM_SIZE ->
                ram[addr - RAM_OFFSET] = v.toByte()
            addr < SFR_SIZE -> writeIo(addr, v)
        }
    }

    private fun readMem(addr: Int): Int {
        return when {
            addr >= lcdRamOffset && addr < lcdRamOffset + LCDRAM_SIZE ->
                lcdRam[addr - lcdRamOffset].toInt() and 0xFF
            addr >= RAM_OFFSET && addr < RAM_OFFSET + RAM_SIZE ->
                ram[addr - RAM_OFFSET].toInt() and 0xFF
            addr < SFR_SIZE -> readIo(addr)
            addr >= romOffset -> readRomByte(addr - romOffset)
            else -> 0
        }
    }

    private fun readIo(addr: Int): Int = when (addr) {
        0x00 -> portRead(PORT_P0)
        0x01 -> pdir[PORT_P0]
        0x02 -> portRead(PORT_P1)
        0x03 -> pdir[PORT_P1]
        0x04 -> portRead(PORT_P2)
        0x05 -> pdir[PORT_P2]
        0x06 -> portRead(PORT_P3)
        0x07 -> pdir[PORT_P3]
        0x08 -> portRead(PORT_P4)
        0x09 -> pdir[PORT_P4]
        0x0B -> pullup[PORT_P0]
        0x0C -> pullup[PORT_P1]
        0x0D -> pullup[PORT_P2]
        0x0E -> pullup[PORT_P3]
        0x0F -> pullup[PORT_P4]
        0x20 -> tx and 0xFF
        0x21 -> (tx ushr 8) and 0xFF
        0x22 -> ty and 0xFF
        0x23 -> (ty ushr 8) and 0xFF
        0x24 -> t1 and 0xFF
        0x25 -> t2 and 0xFF
        0x26 -> t3 and 0xFF
        0x27 -> txm
        0x28 -> tym
        0x29 -> t123m
        0x35 -> 0
        0x37 -> lc
        0x39 -> lm
        0x3A -> intEdge
        0x3B -> cpum
        0x3C -> ireq1
        0x3D -> ireq2
        0x3E -> icon1
        0x3F -> icon2
        else -> 0
    }

    private fun writeIo(addr: Int, value: Int) {
        when (addr) {
            0x00 -> { platch[PORT_P0] = value; emitPortChanged(PORT_P0) }
            0x01 -> { pdir[PORT_P0] = value; emitPortChanged(PORT_P0) }
            0x02 -> { platch[PORT_P1] = value; emitPortChanged(PORT_P1) }
            0x03 -> { pdir[PORT_P1] = value; emitPortChanged(PORT_P1) }
            0x04 -> { platch[PORT_P2] = value; emitPortChanged(PORT_P2) }
            0x05 -> { pdir[PORT_P2] = value; emitPortChanged(PORT_P2) }
            0x06 -> {
                soundToggle((value and 0x40) != 0, (value and 0x20) != 0)
                platch[PORT_P3] = value
                emitPortChanged(PORT_P3)
            }
            0x07 -> { pdir[PORT_P3] = value; emitPortChanged(PORT_P3) }
            0x08 -> { platch[PORT_P4] = value and 0xFE; emitPortChanged(PORT_P4) }
            0x09 -> { pdir[PORT_P4] = value and 0xFE; emitPortChanged(PORT_P4) }
            0x0B -> pullup[PORT_P0] = value
            0x0C -> pullup[PORT_P1] = value
            0x0D -> pullup[PORT_P2] = value
            0x0E -> pullup[PORT_P3] = value
            0x0F -> pullup[PORT_P4] = value
            0x20 -> {
                txLatch = (tx and 0xFF00) or value
                if ((txm and IO_TXM_WCTRL) == 0) tx = txLatch
            }
            0x21 -> {
                txLatch = (tx and 0xFF) or (value shl 8)
                if ((txm and IO_TXM_WCTRL) == 0) tx = txLatch
            }
            0x22 -> {
                ty = (ty and 0xFF00) or value
                tyLatch = ty
            }
            0x23 -> {
                ty = (ty and 0xFF) or (value shl 8)
                tyLatch = ty
            }
            0x24 -> { t1 = value; t1Latch = value }
            0x25 -> {
                if ((t123m and IO_T123M_T2WCTRL) == 0) t2 = value
                t2Latch = value
            }
            0x26 -> { t3 = value; t3Latch = value }
            0x27 -> txm = value
            0x28 -> tym = value
            0x29 -> t123m = value
            0x35 -> {}
            0x37 -> lc = value
            0x39 -> setIoLm(value)
            0x3A -> intEdge = value
            0x3B -> setIoCpum(value)
            0x3C -> ireq1 = ireq1 and value
            0x3D -> ireq2 = ireq2 and value
            0x3E -> icon1 = value
            0x3F -> icon2 = value
        }
    }

    // --- Interrupts & Timers ---

    private fun interrupt(vectorOffset: Int) {
        nWait = 1
        writeMem(spp or sp, pc ushr 8)
        sp = (sp - 1) and 0xFF
        writeMem(spp or sp, pc and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(spp or sp, getPs())
        sp = (sp - 1) and 0xFF
        ifFlag = 1
        goVector(vectorOffset)
    }

    private fun processInterrupts() {
        val active1 = ireq1 and icon1
        if (active1 != 0) {
            for (i in 0 until 8) {
                val bit = 1 shl i
                if ((active1 and bit) != 0) {
                    ireq1 = ireq1 and bit.inv()
                    interrupt(6 + (i shl 1))
                    return
                }
            }
        }
        val active2 = ireq2 and icon2
        if (active2 != 0) {
            for (i in 0 until 6) {
                val bit = 1 shl i
                if ((active2 and bit) != 0) {
                    ireq2 = ireq2 and bit.inv()
                    interrupt(22 + (i shl 1))
                    return
                }
            }
        }
    }

    private fun timersClock(execCycles: Double) {
        if ((txm and IO_TXM_STOP) == 0) {
            timerXCounter -= execCycles
            while (timerXCounter <= 0.0) {
                timerXCounter += mainTimersClockDiv
                tx--
                if (tx < 0) {
                    tx = txLatch
                    ireq1 = ireq1 or IO_IREQ1_TX
                }
            }
        }

        if ((tym and IO_TYM_STOP) == 0) {
            timerYCounter -= execCycles
            while (timerYCounter <= 0.0) {
                timerYCounter += mainTimersClockDiv
                ty--
                if (ty < 0) {
                    ty = tyLatch
                    ireq1 = ireq1 or IO_IREQ1_TY
                }
            }
        }

        timer1Counter -= execCycles
        val t1Step = if ((t123m and IO_T123M_T1SRC) != 0) subTimersClockDiv else mainTimersClockDiv
        while (timer1Counter <= 0.0) {
            timer1Counter += t1Step
            t1--
            if (t1 < 0) {
                t1 = t1Latch
                ireq2 = ireq2 or IO_IREQ2_T1
            }
        }

        timer2Counter -= execCycles
        val t2Step = when {
            (t123m and IO_T123M_T2SRC) != 0 -> mainTimersClockDiv
            (t123m and IO_T123M_T1SRC) != 0 -> subTimersClockDiv * t1Latch.coerceAtLeast(1).toDouble()
            else -> mainTimersClockDiv * t1Latch.coerceAtLeast(1).toDouble()
        }
        while (timer2Counter <= 0.0) {
            timer2Counter += t2Step
            t2--
            if (t2 < 0) {
                t2 = t2Latch
                ireq1 = ireq1 or IO_IREQ1_T2
            }
        }

        timer3Counter -= execCycles
        val t3Step = when {
            (t123m and IO_T123M_T3SRC) != 0 -> subTimersClockDiv
            (t123m and IO_T123M_T1SRC) != 0 -> subTimersClockDiv * t1Latch.coerceAtLeast(1).toDouble()
            else -> mainTimersClockDiv * t1Latch.coerceAtLeast(1).toDouble()
        }
        while (timer3Counter <= 0.0) {
            timer3Counter += t3Step
            t3--
            if (t3 < 0) {
                t3 = t3Latch
                ireq1 = ireq1 or IO_IREQ1_T3
            }
        }
    }

    // --- Processor Status & ALU Helpers (with Mitsubishi 740 T-flag support) ---

    private fun getPs(): Int {
        return (nf shl 7) or
            (vf shl 6) or
            (tf shl 5) or
            (bf shl 4) or
            (df shl 3) or
            (ifFlag shl 2) or
            (zf shl 1) or
            cf
    }

    private fun setPs(ps: Int) {
        nf = (ps ushr 7) and 1
        vf = if ((ps and 0x40) != 0) 1 else 0
        tf = if ((ps and 0x20) != 0) 1 else 0
        bf = if ((ps and 0x10) != 0) 1 else 0
        df = if ((ps and 0x08) != 0) 1 else 0
        ifFlag = if ((ps and 0x04) != 0) 1 else 0
        zf = if ((ps and 0x02) != 0) 1 else 0
        cf = ps and 1
    }

    private fun adc(operand: Int): Int {
        val lhs = if (tf != 0) readMem(x) else a
        var nv = lhs + operand + cf
        if (df != 0 && ((lhs and 0x0F) + (operand and 0x0F) + cf) > 9) {
            nv += 6
        }
        vf = ((((lhs xor operand).inv() and (lhs xor nv)) ushr 7) and 1)
        nf = (nv ushr 7) and 1
        if (df != 0 && nv > 0x99) {
            nv += 0x60
        }
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv > 255) 1 else 0
        return if (tf != 0) {
            writeMem(x, nv and 0xFF)
            3
        } else {
            a = nv and 0xFF
            0
        }
    }

    private fun sbc(operand: Int): Int {
        val lhs = if (tf != 0) readMem(x) else a
        val borrow = if (cf == 0) 1 else 0
        var nv = lhs - operand - borrow
        if (df != 0) {
            if (((lhs and 0x0F) - (operand and 0x0F) - borrow) < 0) {
                nv -= 6
            }
            if (nv < 0) {
                nv -= 0x60
            }
        }
        vf = ((((lhs xor operand) and (lhs xor nv)) ushr 7) and 1)
        nf = (nv ushr 7) and 1
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv >= 0) 1 else 0
        return if (tf != 0) {
            writeMem(x, nv and 0xFF)
            3
        } else {
            a = nv and 0xFF
            0
        }
    }

    private fun ora(operand: Int): Int {
        return if (tf != 0) {
            val nv = (readMem(x) or operand) and 0xFF
            writeMem(x, nv)
            nf = (nv ushr 7) and 1
            zf = if (nv == 0) 1 else 0
            3
        } else {
            a = (a or operand) and 0xFF
            nf = (a ushr 7) and 1
            zf = if (a == 0) 1 else 0
            0
        }
    }

    private fun andOp(operand: Int): Int {
        return if (tf != 0) {
            val nv = readMem(x) and operand
            writeMem(x, nv)
            nf = (nv ushr 7) and 1
            zf = if (nv == 0) 1 else 0
            3
        } else {
            a = a and operand
            nf = (a ushr 7) and 1
            zf = if (a == 0) 1 else 0
            0
        }
    }

    private fun eor(operand: Int): Int {
        return if (tf != 0) {
            val nv = (readMem(x) xor operand) and 0xFF
            writeMem(x, nv)
            nf = (nv ushr 7) and 1
            zf = if (nv == 0) 1 else 0
            3
        } else {
            a = (a xor operand) and 0xFF
            nf = (a ushr 7) and 1
            zf = if (a == 0) 1 else 0
            0
        }
    }

    private fun lda(operand: Int): Int {
        nf = (operand ushr 7) and 1
        zf = if (operand == 0) 1 else 0
        return if (tf != 0) {
            writeMem(x, operand)
            2
        } else {
            a = operand
            0
        }
    }

    private fun cmp(operand: Int): Int {
        val lhs = if (tf != 0) readMem(x) else a
        val tv = lhs - operand
        nf = (tv ushr 7) and 1
        zf = if (tv == 0) 1 else 0
        cf = if (tv >= 0) 1 else 0
        return tf
    }

    private fun compareReg(reg: Int, operand: Int) {
        val tv = reg - operand
        nf = (tv ushr 7) and 1
        zf = if (tv == 0) 1 else 0
        cf = if (tv >= 0) 1 else 0
    }

    private fun setNz(v: Int) {
        nf = (v ushr 7) and 1
        zf = if (v == 0) 1 else 0
    }

    private fun indXAddr(b1: Int): Int {
        return readMem((b1 + x) and 0xFF) or (readMem((b1 + x + 1) and 0xFF) shl 8)
    }

    private fun indYAddr(b1: Int): Int {
        val base = readMem(b1) or (readMem((b1 + 1) and 0xFF) shl 8)
        return (base + y) and 0xFFFF
    }

    private fun relBranch(rel: Int) {
        pc = (pc + rel - ((rel and 0x80) shl 1)) and 0xFFFF
    }

    // --- Execution Loop ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            var execCycles = cpuClockDiv

            if (nStop != 0) {
                if (nWait != 0) {
                    val romAddr = pc - romOffset
                    val b0 = readRomByte(romAddr)
                    val len = INSTR_LENGTH[b0]
                    val b1 = if (len >= 2) readRomByte(romAddr + 1) else 0
                    val b2 = if (len >= 3) readRomByte(romAddr + 2) else 0
                    pc = (pc + len) and 0xFFFF
                    execCycles *= executeOpcode(b0, b1, b2).toDouble()
                    instrCounter++
                }
                timersClock(execCycles)
            }

            if (ifFlag == 0) {
                processInterrupts()
            }

            totalCycles += execCycles
            remaining -= execCycles
        }
        cycleCarry = -remaining
    }

    private fun executeOpcode(op: Int, b1: Int, b2: Int): Int {
        // Fast path for Mitsubishi 740 bit manipulation / bit-branch opcodes across all 8 bits
        val low5 = op and 0x1F
        if ((low5 and 0x03) == 0x03) {
            val bitMask = 1 shl ((op ushr 5) and 7)
            return when (low5) {
                0x03 -> { // BBS bit, A, rel
                    if ((a and bitMask) != 0) { relBranch(b1); 6 } else 4
                }
                0x07 -> { // BBS bit, zp, rel
                    if ((readMem(b1) and bitMask) != 0) { relBranch(b2); 7 } else 5
                }
                0x0B -> { // SEB bit, A
                    a = a or bitMask; 2
                }
                0x0F -> { // SEB bit, zp
                    writeMem(b1, readMem(b1) or bitMask); 5
                }
                0x13 -> { // BBC bit, A, rel
                    if ((a and bitMask) == 0) { relBranch(b1); 6 } else 4
                }
                0x17 -> { // BBC bit, zp, rel
                    if ((readMem(b1) and bitMask) == 0) { relBranch(b2); 7 } else 5
                }
                0x1B -> { // CLB bit, A
                    a = a and bitMask.inv(); 2
                }
                else -> { // 0x1F: CLB bit, zp
                    writeMem(b1, readMem(b1) and bitMask.inv()); 5
                }
            }
        }

        val abs = b1 or (b2 shl 8)
        return when (op) {
            0x00 -> { bf = 1; pc = (pc + 1) and 0xFFFF; interrupt(VADDR_BRK); 7 } // BRK
            0x01 -> 6 + ora(readMem(indXAddr(b1)))
            0x02 -> { // JSR (zp)
                writeMem(spp or sp, pc ushr 8); sp = (sp - 1) and 0xFF
                writeMem(spp or sp, pc and 0xFF); sp = (sp - 1) and 0xFF
                pc = readMem(b1) or (readMem((b1 + 1) and 0xFF) shl 8); 7
            }
            0x05 -> 3 + ora(readMem(b1))
            0x06 -> {
                val nv = readMem(b1) shl 1; writeMem(b1, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 5
            }
            0x08 -> { writeMem(spp or sp, getPs()); sp = (sp - 1) and 0xFF; 3 } // PHP
            0x09 -> 2 + ora(b1)
            0x0A -> {
                val nv = a shl 1; a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if (a == 0) 1 else 0; cf = (nv ushr 8) and 1; 2
            }
            0x0D -> 4 + ora(readMem(abs))
            0x0E -> {
                val nv = readMem(abs) shl 1; writeMem(abs, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 6
            }
            0x10 -> if (nf == 0) { relBranch(b1); 4 } else 2 // BPL
            0x11 -> 6 + ora(readMem(indYAddr(b1)))
            0x12 -> { tf = 0; 2 } // CLT
            0x15 -> 3 + ora(readMem((b1 + x) and 0xFF))
            0x16 -> {
                val addr = (b1 + x) and 0xFF; val nv = readMem(addr) shl 1; writeMem(addr, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 6
            }
            0x18 -> { cf = 0; 2 } // CLC
            0x19 -> 5 + ora(readMem((abs + y) and 0xFFFF))
            0x1A -> { a = (a - 1) and 0xFF; setNz(a); 2 } // DEC A (740)
            0x1D -> 5 + ora(readMem((abs + x) and 0xFFFF))
            0x1E -> {
                val addr = (abs + x) and 0xFFFF; val nv = readMem(addr) shl 1; writeMem(addr, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 7
            }
            0x20 -> { // JSR abs
                writeMem(spp or sp, pc ushr 8); sp = (sp - 1) and 0xFF
                writeMem(spp or sp, pc and 0xFF); sp = (sp - 1) and 0xFF
                pc = abs; 6
            }
            0x21 -> 6 + andOp(readMem(indXAddr(b1)))
            0x22 -> { // JSR \zp (special page 0xFF00 | zp)
                writeMem(spp or sp, pc ushr 8); sp = (sp - 1) and 0xFF
                writeMem(spp or sp, pc and 0xFF); sp = (sp - 1) and 0xFF
                pc = 0xFF00 or b1; 5
            }
            0x24 -> {
                val m = readMem(b1)
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 3
            }
            0x25 -> 3 + andOp(readMem(b1))
            0x26 -> {
                val nv = (readMem(b1) shl 1) or cf; writeMem(b1, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 5
            }
            0x28 -> { sp = (sp + 1) and 0xFF; setPs(readMem(spp or sp)); 4 } // PLP
            0x29 -> 2 + andOp(b1)
            0x2A -> {
                val nv = (a shl 1) or cf; a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if (a == 0) 1 else 0; cf = (nv ushr 8) and 1; 2
            }
            0x2C -> {
                val m = readMem(abs)
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 4
            }
            0x2D -> 4 + andOp(readMem(abs))
            0x2E -> {
                val nv = (readMem(abs) shl 1) or cf; writeMem(abs, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 6
            }
            0x30 -> if (nf != 0) { relBranch(b1); 4 } else 2 // BMI
            0x31 -> 6 + andOp(readMem(indYAddr(b1)))
            0x32 -> { tf = 1; 2 } // SET
            0x35 -> 4 + andOp(readMem((b1 + x) and 0xFF))
            0x36 -> {
                val addr = (b1 + x) and 0xFF; val nv = (readMem(addr) shl 1) or cf; writeMem(addr, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 6
            }
            0x38 -> { cf = 1; 2 } // SEC
            0x39 -> 5 + andOp(readMem((abs + y) and 0xFFFF))
            0x3A -> { a = (a + 1) and 0xFF; setNz(a); 2 } // INC A (740)
            0x3C -> { writeMem(b2, b1); 4 } // LDM #imm, zp
            0x3D -> 5 + andOp(readMem((abs + x) and 0xFFFF))
            0x3E -> {
                val addr = (abs + x) and 0xFFFF; val nv = (readMem(addr) shl 1) or cf; writeMem(addr, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = (nv ushr 8) and 1; 7
            }
            0x40 -> { // RTI
                sp = (sp + 1) and 0xFF; setPs(readMem(spp or sp))
                sp = (sp + 1) and 0xFF; pc = readMem(spp or sp)
                sp = (sp + 1) and 0xFF; pc = pc or (readMem(spp or sp) shl 8); 6
            }
            0x41 -> 6 + eor(readMem(indXAddr(b1)))
            0x42 -> { nStop = 0; 2 } // STP
            0x44 -> { val nv = readMem(b1) xor 0xFF; writeMem(b1, nv); setNz(nv); 5 } // COM zp
            0x45 -> 3 + eor(readMem(b1))
            0x46 -> {
                val prev = readMem(b1); writeMem(b1, prev ushr 1)
                nf = 0; zf = if (prev <= 1) 1 else 0; cf = prev and 1; 5
            }
            0x48 -> { writeMem(spp or sp, a); sp = (sp - 1) and 0xFF; 3 } // PHA
            0x49 -> 2 + eor(b1)
            0x4A -> {
                val prev = a; a = prev ushr 1
                nf = 0; zf = if (prev <= 1) 1 else 0; cf = prev and 1; 2
            }
            0x4C -> { pc = abs; 3 } // JMP abs
            0x4D -> 4 + eor(readMem(abs))
            0x4E -> {
                val prev = readMem(abs); writeMem(abs, prev ushr 1)
                nf = 0; zf = if (prev <= 1) 1 else 0; cf = prev and 1; 6
            }
            0x50 -> if (vf == 0) { relBranch(b1); 4 } else 2 // BVC
            0x51 -> 6 + eor(readMem(indYAddr(b1)))
            0x55 -> 4 + eor(readMem((b1 + x) and 0xFF))
            0x56 -> {
                val addr = (b1 + x) and 0xFF; val prev = readMem(addr); writeMem(addr, prev ushr 1)
                nf = 0; zf = if (prev <= 1) 1 else 0; cf = prev and 1; 6
            }
            0x58 -> { ifFlag = 0; 2 } // CLI
            0x59 -> 5 + eor(readMem((abs + y) and 0xFFFF))
            0x5D -> 5 + eor(readMem((abs + x) and 0xFFFF))
            0x5E -> {
                val addr = (abs + x) and 0xFFFF; val prev = readMem(addr); writeMem(addr, prev ushr 1)
                nf = 0; zf = if (prev <= 1) 1 else 0; cf = prev and 1; 7
            }
            0x60 -> { // RTS (740: no PC+1)
                sp = (sp + 1) and 0xFF; pc = readMem(spp or sp)
                sp = (sp + 1) and 0xFF; pc = pc or (readMem(spp or sp) shl 8); 6
            }
            0x61 -> 6 + adc(readMem(indXAddr(b1)))
            0x62 -> { // MUL zp, X
                val nv = a * readMem((b1 + x) and 0xFF)
                writeMem(spp or sp, nv ushr 8); sp = (sp - 1) and 0xFF
                a = nv and 0xFF; 15
            }
            0x64 -> { setNz(readMem(b1)); 3 } // TST zp
            0x65 -> 3 + adc(readMem(b1))
            0x66 -> {
                val prev = readMem(b1); writeMem(b1, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 5
            }
            0x68 -> { sp = (sp + 1) and 0xFF; a = readMem(spp or sp); setNz(a); 4 } // PLA
            0x69 -> 2 + adc(b1)
            0x6A -> {
                val prev = a; a = (prev ushr 1) or (cf shl 7)
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 2
            }
            0x6C -> { // JMP ind
                pc = readMem(abs) or (readMem((abs + 1) and 0xFFFF) shl 8); 5
            }
            0x6D -> 4 + adc(readMem(abs))
            0x6E -> {
                val prev = readMem(abs); writeMem(abs, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x70 -> if (vf != 0) { relBranch(b1); 4 } else 2 // BVS
            0x71 -> 6 + adc(readMem(indYAddr(b1)))
            0x75 -> 4 + adc(readMem((b1 + x) and 0xFF))
            0x76 -> {
                val addr = (b1 + x) and 0xFF; val prev = readMem(addr); writeMem(addr, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x78 -> { ifFlag = 1; 2 } // SEI
            0x79 -> 5 + adc(readMem((abs + y) and 0xFFFF))
            0x7D -> 5 + adc(readMem((abs + x) and 0xFFFF))
            0x7E -> {
                val addr = (abs + x) and 0xFFFF; val prev = readMem(addr); writeMem(addr, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 7
            }
            0x80 -> { relBranch(b1); 4 } // BRA
            0x81 -> { writeMem(indXAddr(b1), a); 7 }
            0x82 -> { // RRF zp
                val v = readMem(b1); writeMem(b1, ((v ushr 4) or (v shl 4)) and 0xFF); 8
            }
            0x84 -> { writeMem(b1, y); 4 }
            0x85 -> { writeMem(b1, a); 4 }
            0x86 -> { writeMem(b1, x); 4 }
            0x88 -> { y = (y - 1) and 0xFF; setNz(y); 2 } // DEY
            0x8A -> { a = x; setNz(a); 2 } // TXA
            0x8C -> { writeMem(abs, y); 5 }
            0x8D -> { writeMem(abs, a); 7 }
            0x8E -> { writeMem(abs, x); 5 }
            0x90 -> if (cf == 0) { relBranch(b1); 4 } else 2 // BCC
            0x91 -> { writeMem(indYAddr(b1), a); 7 }
            0x94 -> { writeMem((b1 + x) and 0xFF, y); 5 }
            0x95 -> { writeMem((b1 + x) and 0xFF, a); 5 }
            0x96 -> { writeMem((b1 + y) and 0xFF, x); 5 }
            0x98 -> { a = y; setNz(a); 2 } // TYA
            0x99 -> { writeMem((abs + y) and 0xFFFF, a); 6 }
            0x9A -> { sp = x; 2 } // TXS
            0x9D -> { writeMem((abs + x) and 0xFFFF, a); 6 }
            0xA0 -> { y = b1; setNz(y); 2 }
            0xA1 -> 6 + lda(readMem(indXAddr(b1)))
            0xA2 -> { x = b1; setNz(x); 2 }
            0xA4 -> { y = readMem(b1); setNz(y); 3 }
            0xA5 -> 3 + lda(readMem(b1))
            0xA6 -> { x = readMem(b1); setNz(x); 3 }
            0xA8 -> { y = a; setNz(y); 2 } // TAY
            0xA9 -> 2 + lda(b1)
            0xAA -> { x = a; setNz(x); 2 } // TAX
            0xAC -> { y = readMem(abs); setNz(y); 4 }
            0xAD -> 4 + lda(readMem(abs))
            0xAE -> { x = readMem(abs); setNz(x); 4 }
            0xB0 -> if (cf != 0) { relBranch(b1); 4 } else 2 // BCS
            0xB1 -> 6 + lda(readMem(indYAddr(b1)))
            0xB2 -> { pc = readMem(b1) or (readMem((b1 + 1) and 0xFF) shl 8); 4 } // JMP (zp)
            0xB4 -> { y = readMem((b1 + x) and 0xFF); setNz(y); 4 }
            0xB5 -> 4 + lda(readMem((b1 + x) and 0xFF))
            0xB6 -> { x = readMem((b1 + y) and 0xFF); setNz(x); 4 }
            0xB8 -> { vf = 0; 2 } // CLV
            0xB9 -> 5 + lda(readMem((abs + y) and 0xFFFF))
            0xBA -> { x = sp; setNz(x); 2 } // TSX
            0xBC -> { y = readMem((abs + x) and 0xFFFF); setNz(y); 5 }
            0xBD -> 5 + lda(readMem((abs + x) and 0xFFFF))
            0xBE -> { x = readMem((abs + y) and 0xFFFF); setNz(x); 5 }
            0xC0 -> { compareReg(y, b1); 2 }
            0xC1 -> 6 + cmp(readMem(indXAddr(b1)))
            0xC2 -> { nWait = 0; 2 } // WIT
            0xC4 -> { compareReg(y, readMem(b1)); 3 }
            0xC5 -> 3 + cmp(readMem(b1))
            0xC6 -> { val nv = (readMem(b1) - 1) and 0xFF; writeMem(b1, nv); setNz(nv); 5 }
            0xC8 -> { y = (y + 1) and 0xFF; setNz(y); 2 } // INY
            0xC9 -> 2 + cmp(b1)
            0xCA -> { x = (x - 1) and 0xFF; setNz(x); 2 } // DEX
            0xCC -> { compareReg(y, readMem(abs)); 4 }
            0xCD -> 4 + cmp(readMem(abs))
            0xCE -> { val nv = (readMem(abs) - 1) and 0xFF; writeMem(abs, nv); setNz(nv); 6 }
            0xD0 -> if (zf == 0) { relBranch(b1); 4 } else 2 // BNE
            0xD1 -> 6 + cmp(readMem(indYAddr(b1)))
            0xD5 -> 4 + cmp(readMem((b1 + x) and 0xFF))
            0xD6 -> { val addr = (b1 + x) and 0xFF; val nv = (readMem(addr) - 1) and 0xFF; writeMem(addr, nv); setNz(nv); 6 }
            0xD8 -> { df = 0; 2 } // CLD
            0xD9 -> 5 + cmp(readMem((abs + y) and 0xFFFF))
            0xDD -> 5 + cmp(readMem((abs + x) and 0xFFFF))
            0xDE -> { val addr = (abs + x) and 0xFFFF; val nv = (readMem(addr) - 1) and 0xFF; writeMem(addr, nv); setNz(nv); 7 }
            0xE0 -> { compareReg(x, b1); 2 }
            0xE1 -> 6 + sbc(readMem(indXAddr(b1)))
            0xE2 -> { // DIV zp, X
                val dividend = readMem((b1 + x) and 0xFF) or (readMem((b1 + x + 1) and 0xFF) shl 8)
                if (a != 0) {
                    writeMem(spp or sp, dividend % a)
                    sp = (sp - 1) and 0xFF
                    a = (dividend / a) and 0xFF
                }
                16
            }
            0xE4 -> { compareReg(x, readMem(b1)); 3 }
            0xE5 -> 3 + sbc(readMem(b1))
            0xE6 -> { val nv = (readMem(b1) + 1) and 0xFF; writeMem(b1, nv); setNz(nv); 5 }
            0xE8 -> { x = (x + 1) and 0xFF; setNz(x); 2 } // INX
            0xE9 -> 2 + sbc(b1)
            0xEA -> 2 // NOP
            0xEC -> { compareReg(x, readMem(abs)); 4 }
            0xED -> 4 + sbc(readMem(abs))
            0xEE -> { val nv = (readMem(abs) + 1) and 0xFF; writeMem(abs, nv); setNz(nv); 6 }
            0xF0 -> if (zf == 1) { relBranch(b1); 4 } else 2 // BEQ
            0xF1 -> 6 + sbc(readMem(indYAddr(b1)))
            0xF5 -> 4 + sbc(readMem((b1 + x) and 0xFF))
            0xF6 -> { val addr = (b1 + x) and 0xFF; val nv = (readMem(addr) + 1) and 0xFF; writeMem(addr, nv); setNz(nv); 6 }
            0xF8 -> { df = 1; 2 } // SED
            0xF9 -> 5 + sbc(readMem((abs + y) and 0xFFFF))
            0xFD -> 5 + sbc(readMem((abs + x) and 0xFFFF))
            0xFE -> { val addr = (abs + x) and 0xFFFF; val nv = (readMem(addr) + 1) and 0xFF; writeMem(addr, nv); setNz(nv); 7 }
            else -> 2
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        return if ((lm and IO_LM_ENABLE) != 0) {
            lcdRam.copyOf()
        } else {
            EMPTY_LCDRAM.copyOf()
        }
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

    // --- Binary State Export / Import ("KTM3752") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(1536)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(a); w.putByte(x); w.putByte(y); w.putByte(sp); w.putInt(spp)
        w.putByte(getPs())
        w.putByte(nWait); w.putByte(nStop)

        w.putIntArray(pdir)
        w.putIntArray(pullup)
        w.putIntArray(platch)

        w.putDouble(timerXCounter); w.putDouble(timerYCounter)
        w.putDouble(timer1Counter); w.putDouble(timer2Counter); w.putDouble(timer3Counter)
        w.putInt(tx); w.putInt(txLatch)
        w.putInt(ty); w.putInt(tyLatch)
        w.putInt(t1); w.putInt(t1Latch)
        w.putInt(t2); w.putInt(t2Latch)
        w.putInt(t3); w.putInt(t3Latch)
        w.putByte(txm); w.putByte(tym); w.putByte(t123m)

        w.putByte(lc); w.putByte(lm); w.putByte(intEdge); w.putByte(cpum)
        w.putByte(ireq1); w.putByte(ireq2); w.putByte(icon1); w.putByte(icon2)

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
            val nA = r.getByte(); val nX = r.getByte(); val nY = r.getByte(); val nSp = r.getByte()
            val nSpp = r.getInt() and 0x100
            val nPs = r.getByte()
            val nWaitVal = r.getByte() and 1; val nStopVal = r.getByte() and 1

            val nPdir = IntArray(PORT_COUNT)
            val nPullup = IntArray(PORT_COUNT)
            val nPlatch = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPdir) ||
                !r.readIntArrayInto(nPullup) ||
                !r.readIntArrayInto(nPlatch)
            ) return false

            val nTxCnt = r.getDouble(); val nTyCnt = r.getDouble()
            val nT1Cnt = r.getDouble(); val nT2Cnt = r.getDouble(); val nT3Cnt = r.getDouble()
            val nTx = r.getInt() and 0xFFFF; val nTxLatch = r.getInt() and 0xFFFF
            val nTy = r.getInt() and 0xFFFF; val nTyLatch = r.getInt() and 0xFFFF
            val nT1 = r.getInt() and 0xFF; val nT1Latch = r.getInt() and 0xFF
            val nT2 = r.getInt() and 0xFF; val nT2Latch = r.getInt() and 0xFF
            val nT3 = r.getInt() and 0xFF; val nT3Latch = r.getInt() and 0xFF
            val nTxm = r.getByte(); val nTym = r.getByte(); val nT123m = r.getByte()

            val nLc = r.getByte(); val nLm = r.getByte(); val nIntEdge = r.getByte(); val nCpum = r.getByte()
            val nIreq1 = r.getByte(); val nIreq2 = r.getByte(); val nIcon1 = r.getByte(); val nIcon2 = r.getByte()

            val nInstr = r.getLong()
            val nRam = ByteArray(RAM_SIZE)
            val nLcd = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nLcd)) return false

            pc = nPc; a = nA; x = nX; y = nY; sp = nSp
            setPs(nPs)
            nWait = nWaitVal; nStop = nStopVal

            System.arraycopy(nPdir, 0, pdir, 0, PORT_COUNT)
            System.arraycopy(nPullup, 0, pullup, 0, PORT_COUNT)
            System.arraycopy(nPlatch, 0, platch, 0, PORT_COUNT)
            portInput0.fill(0)
            portInput1.fill(0)
            matrixInput.clearPressed()

            timerXCounter = nTxCnt; timerYCounter = nTyCnt
            timer1Counter = nT1Cnt; timer2Counter = nT2Cnt; timer3Counter = nT3Cnt
            tx = nTx; txLatch = nTxLatch; ty = nTy; tyLatch = nTyLatch
            t1 = nT1; t1Latch = nT1Latch; t2 = nT2; t2Latch = nT2Latch; t3 = nT3; t3Latch = nT3Latch
            txm = nTxm; tym = nTym; t123m = nT123m

            lc = nLc
            setIoLm(nLm)
            intEdge = nIntEdge
            setIoCpum(nCpum)
            spp = nSpp
            ireq1 = nIreq1; ireq2 = nIreq2; icon1 = nIcon1; icon2 = nIcon2

            instrCounter = nInstr
            System.arraycopy(nRam, 0, ram, 0, RAM_SIZE)
            System.arraycopy(nLcd, 0, lcdRam, 0, LCDRAM_SIZE)

            cycleCarry = 0.0
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTM3752"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val ADDRESS_SPACE_SIZE = 0x10000

        private const val SFR_SIZE = 0x40
        private const val RAM_SIZE = 0x200
        private const val RAM_OFFSET = 0x40
        private const val LCDRAM_SIZE = 0xB0
        private const val LCDRAM_OFFSET_B0 = 0x40
        private const val LCDRAM_OFFSET_B3 = 0x340
        private val EMPTY_LCDRAM = ByteArray(LCDRAM_SIZE)

        private const val VADDR_RESET = 4
        private const val VADDR_BRK = 34

        private const val IO_INTEDGE_INT0 = 0x01
        private const val IO_INTEDGE_INT1 = 0x02

        private const val IO_IREQ1_INT0 = 0x01
        private const val IO_IREQ1_INT1 = 0x02
        private const val IO_IREQ1_TX = 0x10
        private const val IO_IREQ1_TY = 0x20
        private const val IO_IREQ1_T2 = 0x40
        private const val IO_IREQ1_T3 = 0x80

        private const val IO_IREQ2_T1 = 0x10
        private const val IO_IREQ2_KEYON = 0x20

        private const val IO_TXM_WCTRL = 0x01
        private const val IO_TXM_STOP = 0x80
        private const val IO_TYM_STOP = 0x80

        private const val IO_T123M_T2WCTRL = 0x04
        private const val IO_T123M_T2SRC = 0x08
        private const val IO_T123M_T3SRC = 0x10
        private const val IO_T123M_T1SRC = 0x20

        private const val IO_LM_PAGE0 = 0x04
        private const val IO_LM_ENABLE = 0x08

        private const val IO_CPUM_SPAGE1 = 0x04
        private const val IO_CPUM_MAINDIV8 = 0x40
        private const val IO_CPUM_CLKLOW = 0x80

        private const val SND_CHANNEL = 0

        // Exact 256-entry instruction byte-length table matching M37520.py self._execute
        private val INSTR_LENGTH = intArrayOf(
            // 0x00..0x0F
            1, 2, 2, 2, 1, 2, 2, 3, 1, 2, 1, 1, 1, 3, 3, 2,
            // 0x10..0x1F
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 1, 3, 3, 2,
            // 0x20..0x2F
            3, 2, 2, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0x30..0x3F
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 3, 3, 3, 2,
            // 0x40..0x4F
            1, 2, 1, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0x50..0x5F
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 1, 3, 3, 2,
            // 0x60..0x6F
            1, 2, 2, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0x70..0x7F
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 1, 3, 3, 2,
            // 0x80..0x8F
            2, 2, 2, 2, 2, 2, 2, 3, 1, 1, 1, 1, 3, 3, 3, 2,
            // 0x90..0x9F
            2, 2, 1, 2, 2, 2, 2, 3, 1, 3, 1, 1, 1, 3, 1, 2,
            // 0xA0..0xAF
            2, 2, 2, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0xB0..0xBF
            2, 2, 2, 2, 2, 2, 2, 3, 1, 3, 1, 1, 3, 3, 3, 2,
            // 0xC0..0xCF
            2, 2, 1, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0xD0..0xDF
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 1, 3, 3, 2,
            // 0xE0..0xEF
            2, 2, 2, 2, 2, 2, 2, 3, 1, 2, 1, 1, 3, 3, 3, 2,
            // 0xF0..0xFF
            2, 2, 1, 2, 1, 2, 2, 3, 1, 3, 1, 1, 1, 3, 3, 2
        )

        internal const val PORT_P0 = 0
        internal const val PORT_P1 = 1
        internal const val PORT_P2 = 2
        internal const val PORT_P3 = 3
        internal const val PORT_P4 = 4
        internal const val PORT_COUNT = 5
        internal const val PORT_RES = 5

        internal fun portId(name: String): Int = when (name) {
            "P0" -> PORT_P0
            "P1" -> PORT_P1
            "P2" -> PORT_P2
            "P3" -> PORT_P3
            "P4" -> PORT_P4
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): M37520Core {
            val pullupExt = IntArray(PORT_COUNT)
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

            val directConnections = ArrayList<DirectConnectionBinding>()
            peripherals.optJSONObject("direct_connection")?.let { obj ->
                val inp = obj.optJSONObject("input")
                val out = obj.optJSONObject("output")
                if (inp != null && out != null) {
                    val inPort = portId(inp.optString("port", ""))
                    val outPort = portId(out.optString("port", ""))
                    if (inPort >= 0 && outPort >= 0) {
                        directConnections.add(
                            DirectConnectionBinding(
                                inputPort = inPort,
                                inputMask = inp.optInt("mask", 0),
                                outputPort = outPort,
                                outputMask = out.optInt("mask", 0)
                            )
                        )
                    }
                }
            }

            val svgOutputs = ArrayList<SvgOutputBinding>()
            peripherals.optJSONObject("svg_output")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val el = keys.next()
                    val entry = obj.optJSONObject(el) ?: continue
                    val port = portId(entry.optString("port", ""))
                    if (port >= 0) {
                        svgOutputs.add(
                            SvgOutputBinding(
                                elementId = el,
                                port = port,
                                mask = entry.optInt("mask", 0),
                                activeLevel = entry.optInt("level", 1)
                            )
                        )
                    }
                }
            }

            return M37520Core(
                rom = romBytes,
                clockHz = clockHz,
                pullupExt = pullupExt,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections,
                svgOutputs = svgOutputs
            )
        }
    }
}
