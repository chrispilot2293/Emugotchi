package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Sitronix STK55C324 (65C02-derived) core
 * (Mini Classics Soccer, etc.).
 */
class STK55C324Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    private val p1Pullup: Int,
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

    // CPU registers
    private var pc = 0
    private var a = 0
    private var x = 0
    private var y = 0
    private var sp = 0

    // Processor status flags
    private var nf = 0
    private var vf = 0
    private var tf = 0
    private var bf = 0
    private var df = 0
    private var ifFlag = 0
    private var zf = 0
    private var cf = 0

    // Vectors
    private var addrReset = 0
    private var addrIrq = 0
    private var addrNmi = 0

    // SFRs & power state
    private var control = 0
    private var nStandby = 1
    private var sleepMode = 0
    private var pdirP1 = 0
    private var platchP1 = 0
    private var portInput0P1 = 0
    private var portInput1P1 = 0
    private var p1Int = 0

    // Timers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private val step64Hz = subClockDiv * (SUB_CLOCK / 64).toDouble()
    private val step1Hz = subClockDiv * SUB_CLOCK.toDouble()
    private val step2Hz = subClockDiv * (SUB_CLOCK / 2).toDouble()

    private var counter64Hz = 0.0
    private var timer1Counter = 0.0
    private var fixtimeCounter = 0.0

    private var timer1 = 0xFF
    private var timer1Latch = 0xFF
    private var timerClkLcdContrast = 0xF0
    private var timer1Div = 2
    private var watchTimerCtrl = 0
    private var ireq = 0

    // Sound registers & STK55C324sound state
    private var soundCh1Vol = 0
    private var soundCh2Vol = 0
    private var soundClk = 0
    private var soundCh1Data = 0
    private var soundCh2Data = 0
    private var soundCtrl = 0

    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 256)
    private val sndEnable = BooleanArray(2)
    private val sndClock = IntArray(2)
    private val sndFreq = DoubleArray(2)
    private val sndData = IntArray(2)
    private val sndVolume = DoubleArray(2)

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

        control = 0
        nStandby = 1
        sleepMode = 0

        ram.fill(0)
        lcdRam.fill(0)

        pdirP1 = 0
        platchP1 = 0
        p1Int = 0

        timer1 = 0xFF
        timer1Latch = 0xFF
        timerClkLcdContrast = 0xF0
        timer1Div = 2
        watchTimerCtrl = 0
        ireq = 0

        counter64Hz = 0.0
        timer1Counter = 0.0
        fixtimeCounter = 0.0

        soundCh1Vol = 0
        soundCh2Vol = 0
        soundClk = 0
        soundCh1Data = 0
        soundCh2Data = 0
        soundCtrl = 0

        sndEnable.fill(false)
        sndClock.fill(0)
        sndFreq.fill(0.0)
        sndData.fill(0)
        sndVolume.fill(0.0)
        audioQueue.clear()
        cycleCarry = 0.0

        addrReset = readRomWordLsb(VADDR_RESET)
        addrIrq = readRomWordLsb(VADDR_IRQ)
        addrNmi = readRomWordLsb(VADDR_NMI)
        pc = addrReset
    }

    // --- Sound (STK55C324sound) ---

    private fun soundSetVolume(channel: Int, volume: Int) {
        sndVolume[channel] = (volume and 0xFF).toDouble() / 255.0
        soundUpdateFreq(channel)
    }

    private fun soundSetClock(clock: Int) {
        val prev0 = sndClock[0]
        val prev1 = sndClock[1]
        sndClock[0] = clock and 0x7
        sndClock[1] = (clock ushr 4) and 0x7
        if (prev0 != sndClock[0]) soundUpdateFreq(0)
        if (prev1 != sndClock[1]) soundUpdateFreq(1)
    }

    private fun soundSetData(channel: Int, data: Int) {
        sndData[channel] = data and 0xFF
        soundUpdateFreq(channel)
    }

    private fun soundSetControl(ctrl: Int) {
        val prev0 = sndEnable[0]
        val prev1 = sndEnable[1]
        sndEnable[0] = (ctrl and 0x1) != 0
        sndEnable[1] = (ctrl and 0x4) != 0
        if (prev0 != sndEnable[0]) soundUpdateFreq(0)
        if (prev1 != sndEnable[1]) soundUpdateFreq(1)
    }

    private fun soundUpdateFreq(channel: Int) {
        val en = sndEnable[channel]
        val vol = sndVolume[channel]
        val data = sndData[channel]
        if (en && vol > 0.0 && data > 0) {
            val freq = (clockHz.toDouble() / (2 shl sndClock[channel]).toDouble()) / data.toDouble() / 2.0
            sndFreq[channel] = freq
            audioQueue.emitTone(channel, freq, vol * SND_SQUARENESS_FACTOR, totalCycles)
        } else if (!en && vol > 0.0) {
            audioQueue.emitTone(channel, 0.0, vol, totalCycles)
        } else {
            audioQueue.emitStop(channel, totalCycles)
        }
    }

    // --- Ports & Inputs ---

    private fun portReadP1(): Int {
        return ((pdirP1 and platchP1) or
            (pdirP1.inv() and (portInput0P1.inv() and (portInput1P1 or p1Pullup)))) and 0xFF
    }

    private fun emitPortP1Changed() {
        val value = portReadP1()
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(PORT_P1, value)
        }
        if (directConnections.isNotEmpty()) {
            for (i in directConnections.indices) {
                val dc = directConnections[i]
                if (dc.outputPort == PORT_P1) {
                    pinHandler(dc.inputPort, dc.inputMask, if ((value and dc.outputMask) != 0) 1 else 0)
                }
            }
        }
        if (svgOutputs.isNotEmpty()) {
            for (i in svgOutputs.indices) {
                val so = svgOutputs[i]
                if (so.port == PORT_P1) {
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
        if (port != PORT_P1) return

        val prevPort = portReadP1()
        portInput0P1 = portInput0P1 and mask.inv()
        portInput1P1 = portInput1P1 and mask.inv()
        if (level >= 0) {
            if (level != 0) {
                portInput1P1 = portInput1P1 or mask
            } else {
                portInput0P1 = portInput0P1 or mask
            }
        }
        if ((prevPort and p1Int) > (portReadP1() and p1Int)) {
            ireq = ireq or SFR_IRQ_3
            nStandby = 1
            sleepMode = 0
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

    // --- Memory & SFRs ---

    private fun writeMem(addr: Int, rawValue: Int) {
        val v = rawValue and 0xFF
        val addrOvrlp = addr and 0xFEFF
        when {
            addrOvrlp < LCDRAM_SIZE -> lcdRam[addrOvrlp] = v.toByte()
            addrOvrlp >= RAM_OFFSET && addrOvrlp < RAM_SIZE + RAM_OFFSET ->
                ram[addrOvrlp - RAM_OFFSET] = v.toByte()
            else -> writeSfr(addr, v)
        }
    }

    private fun readMem(addr: Int): Int {
        val addrOvrlp = addr and 0xFEFF
        return when {
            addrOvrlp < LCDRAM_SIZE -> lcdRam[addrOvrlp].toInt() and 0xFF
            addrOvrlp >= RAM_OFFSET && addrOvrlp < RAM_SIZE + RAM_OFFSET ->
                ram[addrOvrlp - RAM_OFFSET].toInt() and 0xFF
            addr >= romOffset -> readRomByte(addr - romOffset)
            else -> readSfr(addr)
        }
    }

    private fun readSfr(addr: Int): Int = when (addr) {
        0x1003 -> ireq
        0x1004 -> portReadP1()
        0x100D -> timer1 and 0xFF
        else -> 0
    }

    private fun writeSfr(addr: Int, value: Int) {
        when (addr) {
            0x1000 -> nStandby = 0
            0x1001 -> sleepMode = value
            0x1002 -> watchTimerCtrl = value
            0x1003 -> ireq = ireq and value
            0x1004 -> {
                platchP1 = value
                emitPortP1Changed()
            }
            0x1005 -> {
                pdirP1 = value
                emitPortP1Changed()
            }
            0x1008 -> {
                soundCh1Vol = value
                soundSetVolume(0, value)
            }
            0x1009 -> {
                soundCh2Vol = value
                soundSetVolume(1, value)
            }
            0x100C -> p1Int = value
            0x100D -> {
                val v = if (value == 0) 1 else value
                timer1 = v
                timer1Latch = v
            }
            0x100E -> {
                timer1Div = 2 shl (value and 0x3)
                timerClkLcdContrast = value
            }
            0x100F -> {
                control = value
                if ((value and SFR_CTRL_NMI_ENBL) != 0) {
                    counter64Hz = 0.0
                }
            }
            0x1010 -> {
                soundClk = value
                soundSetClock(value)
            }
            0x1011 -> {
                soundCh1Data = value
                soundSetData(0, value)
            }
            0x1012 -> {
                soundCh2Data = value
                soundSetData(1, value)
            }
            0x1013 -> {
                soundCtrl = value
                soundSetControl(value)
            }
        }
    }

    // --- Interrupts & Timers ---

    private fun irq() {
        writeMem(sp, pc ushr 8)
        sp = (sp - 1) and 0xFF
        writeMem(sp, pc and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(sp, getPs())
        sp = (sp - 1) and 0xFF
        ifFlag = 1
        pc = addrIrq
    }

    private fun nmi() {
        writeMem(sp, pc ushr 8)
        sp = (sp - 1) and 0xFF
        writeMem(sp, pc and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(sp, getPs())
        sp = (sp - 1) and 0xFF
        pc = addrNmi
    }

    private fun timersClock(execCycles: Double) {
        counter64Hz -= execCycles
        while (counter64Hz <= 0.0) {
            counter64Hz += step64Hz
            if ((control and SFR_CTRL_NMI_ENBL) != 0) {
                nStandby = 1
                sleepMode = sleepMode and 0x01
                nmi()
            }
        }

        if ((control and SFR_CTRL_FIXTIME_INT_ENBL) != 0) {
            fixtimeCounter -= execCycles
            while (fixtimeCounter <= 0.0) {
                fixtimeCounter += if ((watchTimerCtrl and SFR_TIMER_CTRL_FIXTIME_1HZ) != 0) step1Hz else step2Hz
                ireq = ireq or SFR_IRQ_1
                nStandby = 1
                sleepMode = sleepMode and 0x01
            }
        }

        if ((control and SFR_CTRL_TIMER1_ENBL) != 0) {
            timer1Counter -= execCycles
            val step = timer1Div.toDouble()
            while (timer1Counter <= 0.0) {
                timer1Counter += step
                timer1--
                if (timer1 == 0) {
                    timer1 = timer1Latch
                    if ((control and SFR_CTRL_TIMER1_INT_ENBL) != 0) {
                        nStandby = 1
                        ireq = ireq or SFR_IRQ_2
                    }
                }
            }
        }
    }

    // --- Processor Status & ALU Helpers ---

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

    private fun adc(operand: Int) {
        val prevA = a
        var nv = prevA + operand + cf
        if (df != 0 && ((prevA and 0x0F) + (operand and 0x0F) + cf) > 9) {
            nv += 6
        }
        vf = ((((prevA xor operand).inv() and (prevA xor nv)) ushr 7) and 1)
        nf = (nv ushr 7) and 1
        if (df != 0 && nv > 0x99) {
            nv += 0x60
        }
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv > 255) 1 else 0
        a = nv and 0xFF
    }

    private fun sbc(operand: Int) {
        val prevA = a
        val borrow = if (cf == 0) 1 else 0
        var nv = prevA - operand - borrow
        if (df != 0) {
            if (((prevA and 0x0F) - (operand and 0x0F) - borrow) < 0) {
                nv -= 6
            }
            if (nv < 0) {
                nv -= 0x60
            }
        }
        vf = ((((prevA xor operand) and (prevA xor nv)) ushr 7) and 1)
        nf = (nv ushr 7) and 1
        zf = if ((nv and 0xFF) == 0) 1 else 0
        cf = if (nv >= 0) 1 else 0
        a = nv and 0xFF
    }

    private fun readAbsAddr(): Int {
        return readMem(pc) or (readMem((pc + 1) and 0xFFFF) shl 8)
    }

    private fun readIndXAddr(): Int {
        val zp = readMem(pc) + x
        return readMem(zp and 0xFF) or (readMem((zp + 1) and 0xFF) shl 8)
    }

    private fun readIndYBase(): Int {
        val zp = readMem(pc)
        return readMem(zp) or (readMem((zp + 1) and 0xFF) shl 8)
    }

    private fun readZpIndAddr(): Int {
        val zp = readMem(pc)
        return readMem(zp) or (readMem((zp + 1) and 0xFF) shl 8)
    }

    private fun branch(cond: Boolean): Int {
        if (cond) {
            val rel = readMem(pc)
            val prevPc = (pc + 1) and 0xFFFF
            pc = (prevPc + rel - ((rel and 0x80) shl 1)) and 0xFFFF
            return if ((pc xor prevPc) > 255) 4 else 3
        }
        pc = (pc + 1) and 0xFFFF
        return 2
    }

    private fun setNz(v: Int) {
        nf = (v ushr 7) and 1
        zf = if (v == 0) 1 else 0
    }

    private fun compareReg(reg: Int, operand: Int) {
        val tv = reg - operand
        nf = (tv ushr 7) and 1
        zf = if (tv == 0) 1 else 0
        cf = if (tv >= 0) 1 else 0
    }

    // --- Execution Loop ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            var execCycles = 64.0
            if ((sleepMode and SFR_SLEEP_MODE_1) == 0) {
                if (nStandby != 0 &&
                    ((sleepMode and SFR_SLEEP_MODE_2) == 0 || (watchTimerCtrl and SFR_TIMER_CTRL_CLKSRC32) != 0)
                ) {
                    if (ifFlag == 0 && ireq != 0) {
                        if ((ireq and (SFR_IRQ_1 or SFR_IRQ_2 or SFR_IRQ_3)) != 0) {
                            irq()
                        }
                    }

                    val opcode = readRomByte(pc)
                    pc = (pc + 1) and 0xFFFF
                    execCycles = executeOpcode(opcode).toDouble()
                    instrCounter++

                    if ((watchTimerCtrl and SFR_TIMER_CTRL_CLKSRC32) != 0) {
                        execCycles *= subClockDiv
                    }
                }
                timersClock(execCycles)
            }
            totalCycles += execCycles
            remaining -= execCycles
        }
        cycleCarry = -remaining
    }

    private fun executeOpcode(opcode: Int): Int {
        return when (opcode) {
            0x00 -> { bf = 1; irq(); 7 } // BRK
            0x01 -> { a = a or readMem(readIndXAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 6 }
            0x04 -> { // TSB zp
                val zp = readMem(pc); val res = (readMem(zp) or a) and 0xFF
                pc = (pc + 1) and 0xFFFF; zf = if (res == 0) 1 else 0; writeMem(zp, res); 5
            }
            0x05 -> { a = a or readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x06 -> {
                val zp = readMem(pc); val nv = readMem(zp) shl 1
                writeMem(zp, nv and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 5
            }
            0x08 -> { writeMem(sp, getPs()); sp = (sp - 1) and 0xFF; 3 } // PHP
            0x09 -> { a = a or readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(a); 2 }
            0x0A -> {
                val nv = a shl 1; a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if (a == 0) 1 else 0; cf = (nv ushr 8) and 1; 2
            }
            0x0C -> { // TSB abs
                val addr = readAbsAddr(); val res = (readMem(addr) or a) and 0xFF
                pc = (pc + 2) and 0xFFFF; zf = if (res == 0) 1 else 0; writeMem(addr, res); 6
            }
            0x0D -> { a = a or readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(a); 4 }
            0x0E -> {
                val addr = readAbsAddr(); val nv = readMem(addr) shl 1
                writeMem(addr, nv and 0xFF); pc = (pc + 2) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 6
            }
            0x10 -> branch(nf == 0) // BPL
            0x11 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                a = a or readMem(addr); pc = (pc + 1) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 6 else 5
            }
            0x12 -> { a = a or readMem(readZpIndAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 5 } // ORA (zp)
            0x14 -> { // TRB zp
                val zp = readMem(pc); val res = readMem(zp) and (a xor 0xFF)
                pc = (pc + 1) and 0xFFFF; zf = if (res == 0) 1 else 0; writeMem(zp, res); 5
            }
            0x15 -> { a = a or readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x16 -> {
                val addr = (readMem(pc) + x) and 0xFF; val nv = readMem(addr) shl 1
                writeMem(addr, nv and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 6
            }
            0x18 -> { cf = 0; 2 } // CLC
            0x19 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                a = a or readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0x1A -> { a = (a + 1) and 0xFF; setNz(a); 2 } // INC A
            0x1C -> { // TRB abs
                val addr = readAbsAddr(); val res = readMem(addr) and (a xor 0xFF)
                pc = (pc + 2) and 0xFFFF; zf = if (res == 0) 1 else 0; writeMem(addr, res); 6
            }
            0x1D -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                a = a or readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0x1E -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val nv = readMem(addr) shl 1; writeMem(addr, nv and 0xFF); pc = (pc + 2) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0
                if ((base xor addr) > 255) 7 else 6
            }
            0x20 -> { // JSR abs
                val retPc = (pc + 1) and 0xFFFF
                writeMem(sp, retPc ushr 8); sp = (sp - 1) and 0xFF
                writeMem(sp, retPc and 0xFF); sp = (sp - 1) and 0xFF
                pc = readMem(pc) or (readMem(retPc) shl 8); 6
            }
            0x21 -> { a = a and readMem(readIndXAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 6 }
            0x24 -> {
                val m = readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 3
            }
            0x25 -> { a = a and readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x26 -> {
                val zp = readMem(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) shl 1) or cf; writeMem(zp, nv and 0xFF)
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 5
            }
            0x28 -> { sp = (sp + 1) and 0xFF; setPs(readMem(sp)); 4 } // PLP
            0x29 -> { a = a and readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(a); 2 }
            0x2A -> {
                val nv = (a shl 1) or cf; a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if (a == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 2
            }
            0x2C -> {
                val m = readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 4
            }
            0x2D -> { a = a and readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(a); 4 }
            0x2E -> {
                val addr = readAbsAddr(); val nv = (readMem(addr) shl 1) or cf
                writeMem(addr, nv and 0xFF); pc = (pc + 2) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 5
            }
            0x30 -> branch(nf != 0) // BMI
            0x31 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                a = a and readMem(addr); pc = (pc + 1) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 6 else 5
            }
            0x32 -> { a = a and readMem(readZpIndAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 5 } // AND (zp)
            0x34 -> { // BIT zp, X
                val m = readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 4
            }
            0x35 -> { a = a and readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(a); 6 }
            0x36 -> {
                val addr = (readMem(pc) + x) and 0xFF; val nv = (readMem(addr) shl 1) or cf
                writeMem(addr, nv and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 6
            }
            0x38 -> { cf = 1; 2 } // SEC
            0x39 -> {
                val addr = (readAbsAddr() + y) and 0xFFFF
                a = a and readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a); 4
            }
            0x3A -> { a = (a - 1) and 0xFF; setNz(a); 2 } // DEC A
            0x3C -> { // BIT abs, X
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val m = readMem(addr); pc = (pc + 2) and 0xFFFF
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0
                if ((base xor addr) > 255) 5 else 4
            }
            0x3D -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                a = a and readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0x3E -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val nv = (readMem(addr) shl 1) or cf; writeMem(addr, nv and 0xFF); pc = (pc + 2) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0
                if ((base xor addr) > 255) 7 else 6
            }
            0x40 -> { // RTI
                sp = (sp + 1) and 0xFF; setPs(readMem(sp))
                sp = (sp + 1) and 0xFF; pc = readMem(sp)
                sp = (sp + 1) and 0xFF; pc = pc or (readMem(sp) shl 8); 6
            }
            0x41 -> { a = a xor readMem(readIndXAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 4 }
            0x45 -> { a = a xor readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x46 -> {
                val addr = readMem(pc); val prev = readMem(addr)
                writeMem(addr, prev ushr 1); pc = (pc + 1) and 0xFFFF
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1; 5
            }
            0x48 -> { writeMem(sp, a); sp = (sp - 1) and 0xFF; 3 } // PHA
            0x49 -> { a = a xor readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(a); 2 }
            0x4A -> {
                val prev = a; a = prev ushr 1
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1; 2
            }
            0x4C -> { pc = readAbsAddr(); 3 } // JMP abs
            0x4D -> { a = a xor readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(a); 4 }
            0x4E -> {
                val addr = readAbsAddr(); val prev = readMem(addr)
                writeMem(addr, prev ushr 1); pc = (pc + 2) and 0xFFFF
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x50 -> branch(vf == 0) // BVC
            0x51 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                a = a xor readMem(addr); pc = (pc + 1) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 6 else 5
            }
            0x52 -> { a = a xor readMem(readZpIndAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 5 } // EOR (zp)
            0x55 -> { a = a xor readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(a); 4 }
            0x56 -> {
                val addr = (readMem(pc) + x) and 0xFF; val prev = readMem(addr)
                writeMem(addr, prev ushr 1); pc = (pc + 1) and 0xFFFF
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x58 -> { ifFlag = 0; 2 } // CLI
            0x59 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                a = a xor readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0x5A -> { writeMem(sp, y); sp = (sp - 1) and 0xFF; 3 } // PHY
            0x5D -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                a = a xor readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0x5E -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val prev = readMem(addr); writeMem(addr, prev ushr 1); pc = (pc + 2) and 0xFFFF
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1
                if ((base xor addr) > 255) 7 else 6
            }
            0x60 -> { // RTS
                sp = (sp + 1) and 0xFF; pc = readMem(sp)
                sp = (sp + 1) and 0xFF; pc = (pc or (readMem(sp) shl 8))
                pc = (pc + 1) and 0xFFFF; 6
            }
            0x61 -> { adc(readMem(readIndXAddr())); pc = (pc + 1) and 0xFFFF; 6 }
            0x64 -> { writeMem(readMem(pc), 0); pc = (pc + 1) and 0xFFFF; 3 } // STZ zp
            0x65 -> { adc(readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0x66 -> {
                val zp = readMem(pc); pc = (pc + 1) and 0xFFFF
                val prev = readMem(zp); writeMem(zp, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 5
            }
            0x68 -> { sp = (sp + 1) and 0xFF; a = readMem(sp); setNz(a); 4 } // PLA
            0x69 -> { adc(readMem(pc)); pc = (pc + 1) and 0xFFFF; 2 }
            0x6A -> {
                val prev = a; a = (prev ushr 1) or (cf shl 7)
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 2
            }
            0x6C -> { // JMP ind
                val ptr = readAbsAddr()
                pc = readMem(ptr) or (readMem((ptr + 1) and 0xFFFF) shl 8); 6
            }
            0x6D -> { adc(readMem(readAbsAddr())); pc = (pc + 2) and 0xFFFF; 4 }
            0x6E -> {
                val addr = readAbsAddr(); val prev = readMem(addr)
                writeMem(addr, (prev ushr 1) or (cf shl 7)); pc = (pc + 2) and 0xFFFF
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x70 -> branch(vf != 0) // BVS
            0x71 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                adc(readMem(addr)); pc = (pc + 1) and 0xFFFF
                if ((base xor addr) > 255) 6 else 5
            }
            0x72 -> { adc(readMem(readZpIndAddr())); pc = (pc + 1) and 0xFFFF; 6 } // ADC (zp)
            0x74 -> { writeMem((readMem(pc) + x) and 0xFF, 0); pc = (pc + 1) and 0xFFFF; 4 } // STZ zp, X
            0x75 -> { adc(readMem((readMem(pc) + x) and 0xFF)); pc = (pc + 1) and 0xFFFF; 5 }
            0x76 -> {
                val addr = (readMem(pc) + x) and 0xFF; val prev = readMem(addr)
                writeMem(addr, (prev ushr 1) or (cf shl 7)); pc = (pc + 1) and 0xFFFF
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 6
            }
            0x78 -> { ifFlag = 1; 2 } // SEI
            0x79 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                adc(readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0x7A -> { sp = (sp + 1) and 0xFF; y = readMem(sp); setNz(y); 4 } // PLY
            0x7C -> { // JMP (abs, X)
                val ptr = (readAbsAddr() + x) and 0xFFFF
                pc = readMem(ptr) or (readMem((ptr + 1) and 0xFFFF) shl 8); 6
            }
            0x7D -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                adc(readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0x7E -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val prev = readMem(addr); writeMem(addr, (prev ushr 1) or (cf shl 7)); pc = (pc + 2) and 0xFFFF
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1
                if ((base xor addr) > 255) 7 else 6
            }
            0x80 -> branch(true) // BRA
            0x81 -> { writeMem(readIndXAddr(), a); pc = (pc + 1) and 0xFFFF; 6 }
            0x84 -> { writeMem(readMem(pc), y); pc = (pc + 1) and 0xFFFF; 3 }
            0x85 -> { writeMem(readMem(pc), a); pc = (pc + 1) and 0xFFFF; 3 }
            0x86 -> { writeMem(readMem(pc), x); pc = (pc + 1) and 0xFFFF; 3 }
            0x88 -> { y = (y - 1) and 0xFF; setNz(y); 2 } // DEY
            0x89 -> { // BIT #imm
                val m = readMem(pc); pc = (pc + 1) and 0xFFFF
                nf = (m ushr 7) and 1; vf = if ((m and 0x40) != 0) 1 else 0; zf = if ((a and m) == 0) 1 else 0; 2
            }
            0x8A -> { a = x; setNz(a); 2 } // TXA
            0x8C -> { writeMem(readAbsAddr(), y); pc = (pc + 2) and 0xFFFF; 4 }
            0x8D -> { writeMem(readAbsAddr(), a); pc = (pc + 2) and 0xFFFF; 4 }
            0x8E -> { writeMem(readAbsAddr(), x); pc = (pc + 2) and 0xFFFF; 4 }
            0x90 -> branch(cf == 0) // BCC
            0x91 -> {
                val base = readIndYBase(); writeMem((base + y) and 0xFFFF, a); pc = (pc + 1) and 0xFFFF; 6
            }
            0x92 -> { writeMem(readZpIndAddr(), a); pc = (pc + 1) and 0xFFFF; 6 } // STA (zp)
            0x94 -> { writeMem((readMem(pc) + x) and 0xFF, y); pc = (pc + 1) and 0xFFFF; 4 }
            0x95 -> { writeMem((readMem(pc) + x) and 0xFF, a); pc = (pc + 1) and 0xFFFF; 4 }
            0x96 -> { writeMem((readMem(pc) + y) and 0xFF, x); pc = (pc + 1) and 0xFFFF; 4 }
            0x98 -> { a = y; setNz(a); 2 } // TYA
            0x99 -> { writeMem((readAbsAddr() + y) and 0xFFFF, a); pc = (pc + 2) and 0xFFFF; 5 }
            0x9A -> { sp = x; 2 } // TXS
            0x9C -> { writeMem(readAbsAddr(), 0); pc = (pc + 2) and 0xFFFF; 4 } // STZ abs
            0x9D -> { writeMem((readAbsAddr() + x) and 0xFFFF, a); pc = (pc + 2) and 0xFFFF; 5 }
            0x9E -> { writeMem((readAbsAddr() + x) and 0xFFFF, 0); pc = (pc + 2) and 0xFFFF; 5 } // STZ abs, X
            0xA0 -> { y = readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(y); 2 }
            0xA1 -> { a = readMem(readIndXAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 6 }
            0xA2 -> { x = readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(x); 2 }
            0xA4 -> { y = readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(y); 3 }
            0xA5 -> { a = readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0xA6 -> { x = readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(x); 3 }
            0xA8 -> { y = a; setNz(y); 2 } // TAY
            0xA9 -> { a = readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(a); 2 }
            0xAA -> { x = a; setNz(x); 2 } // TAX
            0xAC -> { y = readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(y); 4 }
            0xAD -> { a = readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(a); 4 }
            0xAE -> { x = readMem(readAbsAddr()); pc = (pc + 2) and 0xFFFF; setNz(x); 4 }
            0xB0 -> branch(cf != 0) // BCS
            0xB1 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                a = readMem(addr); pc = (pc + 1) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 6 else 5
            }
            0xB2 -> { a = readMem(readZpIndAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 5 } // LDA (zp)
            0xB4 -> { y = readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(y); 4 }
            0xB5 -> { a = readMem((readMem(pc) + x) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(a); 4 }
            0xB6 -> { x = readMem((readMem(pc) + y) and 0xFF); pc = (pc + 1) and 0xFFFF; setNz(x); 4 }
            0xB8 -> { vf = 0; 2 } // CLV
            0xB9 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                a = readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0xBA -> { x = sp; setNz(x); 2 } // TSX
            0xBC -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                y = readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(y)
                if ((base xor addr) > 255) 5 else 4
            }
            0xBD -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                a = readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(a)
                if ((base xor addr) > 255) 5 else 4
            }
            0xBE -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                x = readMem(addr); pc = (pc + 2) and 0xFFFF; setNz(x)
                if ((base xor addr) > 255) 5 else 4
            }
            0xC0 -> { compareReg(y, readMem(pc)); pc = (pc + 1) and 0xFFFF; 2 }
            0xC1 -> { compareReg(a, readMem(readIndXAddr())); pc = (pc + 1) and 0xFFFF; 6 }
            0xC4 -> { compareReg(y, readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0xC5 -> { compareReg(a, readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0xC6 -> {
                val zp = readMem(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) - 1) and 0xFF; writeMem(zp, nv); setNz(nv); 5
            }
            0xC8 -> { y = (y + 1) and 0xFF; setNz(y); 2 } // INY
            0xC9 -> { compareReg(a, readMem(pc)); pc = (pc + 1) and 0xFFFF; 2 }
            0xCA -> { x = (x - 1) and 0xFF; setNz(x); 2 } // DEX
            0xCC -> { compareReg(y, readMem(readAbsAddr())); pc = (pc + 2) and 0xFFFF; 3 }
            0xCD -> { compareReg(a, readMem(readAbsAddr())); pc = (pc + 2) and 0xFFFF; 4 }
            0xCE -> {
                val addr = readAbsAddr(); val nv = (readMem(addr) - 1) and 0xFF
                writeMem(addr, nv); pc = (pc + 2) and 0xFFFF; setNz(nv); 5
            }
            0xD0 -> branch(zf == 0) // BNE
            0xD1 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                compareReg(a, readMem(addr)); pc = (pc + 1) and 0xFFFF
                if ((base xor addr) > 255) 6 else 5
            }
            0xD2 -> { compareReg(a, readMem(readZpIndAddr())); pc = (pc + 1) and 0xFFFF; 5 } // CMP (zp)
            0xD5 -> { compareReg(a, readMem((readMem(pc) + x) and 0xFF)); pc = (pc + 1) and 0xFFFF; 4 }
            0xD6 -> {
                val addr = (readMem(pc) + x) and 0xFF; val nv = (readMem(addr) - 1) and 0xFF
                writeMem(addr, nv); pc = (pc + 1) and 0xFFFF; setNz(nv); 6
            }
            0xD8 -> { df = 0; 2 } // CLD
            0xD9 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                compareReg(a, readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0xDA -> { writeMem(sp, x); sp = (sp - 1) and 0xFF; 3 } // PHX
            0xDD -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                compareReg(a, readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0xDE -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val nv = (readMem(addr) - 1) and 0xFF; writeMem(addr, nv); pc = (pc + 2) and 0xFFFF; setNz(nv); 7
            }
            0xE0 -> { compareReg(x, readMem(pc)); pc = (pc + 1) and 0xFFFF; 2 }
            0xE1 -> { sbc(readMem(readIndXAddr())); pc = (pc + 1) and 0xFFFF; 6 }
            0xE4 -> { compareReg(x, readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0xE5 -> { sbc(readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0xE6 -> {
                val zp = readMem(pc); pc = (pc + 1) and 0xFFFF
                val nv = (readMem(zp) + 1) and 0xFF; writeMem(zp, nv); setNz(nv); 5
            }
            0xE8 -> { x = (x + 1) and 0xFF; setNz(x); 2 } // INX
            0xE9 -> { sbc(readMem(pc)); pc = (pc + 1) and 0xFFFF; 2 }
            0xEA -> 2 // NOP
            0xEC -> { compareReg(x, readMem(readAbsAddr())); pc = (pc + 2) and 0xFFFF; 4 }
            0xED -> { sbc(readMem(readAbsAddr())); pc = (pc + 2) and 0xFFFF; 4 }
            0xEE -> {
                val addr = readAbsAddr(); val nv = (readMem(addr) + 1) and 0xFF
                writeMem(addr, nv); pc = (pc + 2) and 0xFFFF; setNz(nv); 6
            }
            0xF0 -> branch(zf != 0) // BEQ
            0xF1 -> {
                val base = readIndYBase(); val addr = (base + y) and 0xFFFF
                sbc(readMem(addr)); pc = (pc + 1) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0xF2 -> { sbc(readMem(readZpIndAddr())); pc = (pc + 1) and 0xFFFF; 6 } // SBC (zp)
            0xF5 -> { sbc(readMem((readMem(pc) + x) and 0xFF)); pc = (pc + 1) and 0xFFFF; 4 }
            0xF6 -> {
                val addr = (readMem(pc) + x) and 0xFF; val nv = (readMem(addr) + 1) and 0xFF
                writeMem(addr, nv); pc = (pc + 1) and 0xFFFF; setNz(nv); 6
            }
            0xF8 -> { df = 1; 2 } // SED
            0xF9 -> {
                val base = readAbsAddr(); val addr = (base + y) and 0xFFFF
                sbc(readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0xFA -> { sp = (sp + 1) and 0xFF; x = readMem(sp); setNz(x); 4 } // PLX
            0xFD -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                sbc(readMem(addr)); pc = (pc + 2) and 0xFFFF
                if ((base xor addr) > 255) 5 else 4
            }
            0xFE -> {
                val base = readAbsAddr(); val addr = (base + x) and 0xFFFF
                val nv = (readMem(addr) + 1) and 0xFF; writeMem(addr, nv); pc = (pc + 2) and 0xFFFF; setNz(nv); 7
            }
            else -> 2
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        return if ((control and SFR_CTRL_LCD_ENBL) != 0 && (sleepMode and SFR_SLEEP_MODE_1) == 0) {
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

    // --- Binary State Export / Import ("KTSTK55") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(1024)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(a); w.putByte(x); w.putByte(y); w.putByte(sp)
        w.putByte(getPs())

        w.putByte(control); w.putByte(nStandby); w.putByte(sleepMode)
        w.putByte(pdirP1); w.putByte(platchP1); w.putByte(p1Int)

        w.putDouble(counter64Hz); w.putDouble(timer1Counter); w.putDouble(fixtimeCounter)
        w.putInt(timer1); w.putInt(timer1Latch)
        w.putByte(timerClkLcdContrast); w.putInt(timer1Div)
        w.putByte(watchTimerCtrl); w.putByte(ireq)

        w.putByte(soundCh1Vol); w.putByte(soundCh2Vol); w.putByte(soundClk)
        w.putByte(soundCh1Data); w.putByte(soundCh2Data); w.putByte(soundCtrl)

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
            val nPs = r.getByte()

            val nCtrl = r.getByte(); val nStdby = r.getByte() and 1; val nSleep = r.getByte()
            val nPdir = r.getByte(); val nPlatch = r.getByte(); val nP1Int = r.getByte()

            val nCnt64 = r.getDouble(); val nTm1Cnt = r.getDouble(); val nFixCnt = r.getDouble()
            val nTm1 = r.getInt().coerceIn(1, 255); val nTm1Latch = r.getInt().coerceIn(1, 255)
            val nTmClkCon = r.getByte(); val nTm1Div = r.getInt().coerceAtLeast(1)
            val nWatchCtrl = r.getByte(); val nIreq = r.getByte()

            val nVol1 = r.getByte(); val nVol2 = r.getByte(); val nSClk = r.getByte()
            val nDat1 = r.getByte(); val nDat2 = r.getByte(); val nSCtrl = r.getByte()

            val nInstr = r.getLong()
            val nRam = ByteArray(RAM_SIZE)
            val nLcd = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nLcd)) return false

            pc = nPc; a = nA; x = nX; y = nY; sp = nSp
            setPs(nPs)

            control = nCtrl; nStandby = nStdby; sleepMode = nSleep
            pdirP1 = nPdir; platchP1 = nPlatch; p1Int = nP1Int
            portInput0P1 = 0; portInput1P1 = 0
            matrixInput.clearPressed()

            counter64Hz = nCnt64; timer1Counter = nTm1Cnt; fixtimeCounter = nFixCnt
            timer1 = nTm1; timer1Latch = nTm1Latch
            timerClkLcdContrast = nTmClkCon; timer1Div = nTm1Div
            watchTimerCtrl = nWatchCtrl; ireq = nIreq

            soundCh1Vol = nVol1; soundCh2Vol = nVol2; soundClk = nSClk
            soundCh1Data = nDat1; soundCh2Data = nDat2; soundCtrl = nSCtrl
            sndVolume[0] = nVol1.toDouble() / 255.0
            sndVolume[1] = nVol2.toDouble() / 255.0
            sndClock[0] = nSClk and 7
            sndClock[1] = (nSClk ushr 4) and 7
            sndData[0] = nDat1
            sndData[1] = nDat2
            sndEnable[0] = (nSCtrl and 1) != 0
            sndEnable[1] = (nSCtrl and 4) != 0

            instrCounter = nInstr
            System.arraycopy(nRam, 0, ram, 0, RAM_SIZE)
            System.arraycopy(nLcd, 0, lcdRam, 0, LCDRAM_SIZE)

            cycleCarry = 0.0
            audioQueue.clear()
            soundUpdateFreq(0)
            soundUpdateFreq(1)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTSTK55"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val ADDRESS_SPACE_SIZE = 0x10000

        private const val RAM_SIZE = 0xA0
        private const val RAM_OFFSET = 0x40
        private const val LCDRAM_SIZE = 0x40
        private val EMPTY_LCDRAM = ByteArray(LCDRAM_SIZE)

        private const val SFR_SLEEP_MODE_1 = 0x01
        private const val SFR_SLEEP_MODE_2 = 0x02

        private const val SFR_TIMER_CTRL_FIXTIME_1HZ = 0x02
        private const val SFR_TIMER_CTRL_CLKSRC32 = 0x10

        private const val SFR_IRQ_1 = 0x01
        private const val SFR_IRQ_2 = 0x02
        private const val SFR_IRQ_3 = 0x04

        private const val SFR_CTRL_TIMER1_INT_ENBL = 0x02
        private const val SFR_CTRL_NMI_ENBL = 0x04
        private const val SFR_CTRL_TIMER1_ENBL = 0x08
        private const val SFR_CTRL_LCD_ENBL = 0x10
        private const val SFR_CTRL_FIXTIME_INT_ENBL = 0x40

        private const val VADDR_NMI = 0xFFFA
        private const val VADDR_RESET = 0xFFFC
        private const val VADDR_IRQ = 0xFFFE

        private const val SND_SQUARENESS_FACTOR = 5.0

        internal const val PORT_P1 = 0
        internal const val PORT_COUNT = 1
        internal const val PORT_RES = 1

        internal fun portId(name: String): Int = when (name) {
            "P1" -> PORT_P1
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): STK55C324Core {
            val p1Pullup = (maskOptions.optJSONObject("port_pullup")?.optInt("P1", 0) ?: 0) and 0xFF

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

            return STK55C324Core(
                rom = romBytes,
                clockHz = clockHz,
                p1Pullup = p1Pullup,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections,
                svgOutputs = svgOutputs
            )
        }
    }
}
