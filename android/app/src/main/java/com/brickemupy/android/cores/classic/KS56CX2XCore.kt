package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject
import java.util.Locale

/**
 * 100% pure-Kotlin (ART) opcode-accurate Samsung KS56C220 / KS56CX2X 4-bit core
 * (Micon KC-32, GA-878, etc.).
 */
class KS56CX2XCore internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnections: List<DirectConnectionBinding> = emptyList()
) : KotlinClassicCore {

    internal data class DirectConnectionBinding(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size.coerceAtLeast(1)
    private val romPow2Mask = if (rom.isNotEmpty() && (rom.size and (rom.size - 1)) == 0) rom.size - 1 else 0
    private val romGetMask = if (rom.isNotEmpty()) (1 shl (32 - Integer.numberOfLeadingZeros(rom.size))) - 1 else 0

    // Memory (4-bit nibbles stored as 0..15)
    private val ram = ByteArray(RAM_SIZE)

    // CPU & system registers
    private var pc = 0
    private var cy = 0
    private var sp = 0

    private var mbe = 0
    private var mbs = 0
    private var rbe = 0
    private var rbs = 0
    private var sbs = 0
    private var tmod2h = 0xFF
    private var wdtm = 0
    private var bt = 0
    private var btm = 0
    private var ist = 0
    private var sk = 0
    private var scc = 0

    private var wml = 0
    private var wmh = 0

    private var tm0l = 0
    private var tm0h = 0
    private var t0 = 0
    private var tmod0 = 0xFF

    private var ime = 0
    private var ips = 0
    private var pccMode = 0
    private var pccClock = 0
    private var im0 = 0
    private var im1 = 0
    private var im2 = 0
    private var inta = 0
    private var intc = 0
    private var inte = 0
    private var intf = 0
    private var intg = 0
    private var inth = 0

    // Ports: [0] = external low mask, [1] = external high mask
    private val portIn0 = IntArray(PORT_COUNT)
    private val portIn1 = IntArray(PORT_COUNT)
    private val portOutLatch = IntArray(PORT_COUNT)

    private var poga = 0
    private var pogb = 0
    private var pm3 = 0
    private var pm6 = 0

    // Timers & clock dividers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private var cpuClockDiv = MAIN_CLOCK_DIV[0].toDouble()

    private var instrCounter = 0L
    private var basicTimerCounter = 0.0
    private var t0TimerCounter = 0.0
    private var watchTimerCounter = 0.0
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Pin-toggling audio queue
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 256)

    // Matrix input controller
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }

    init {
        internalReset()
    }

    private fun romIndex(addr: Int): Int {
        if (romPow2Mask != 0) return addr and romPow2Mask
        val m = addr % romSize
        return if (m < 0) m + romSize else m
    }

    private fun readRomByte(addr: Int): Int = rom[romIndex(addr)].toInt() and 0xFF

    private fun readRomWord(addr: Int): Int =
        (readRomByte(addr) shl 8) or readRomByte(addr + 1)

    private fun readRomBytes(addr: Int, count: Int): Int {
        var result = 0
        for (i in 0 until count) {
            result = (result shl 8) or readRomByte(addr + i)
        }
        return result
    }

    private fun soundToggle(halfWave1: Int, halfWave2: Int) {
        if (halfWave1 != halfWave2) {
            val amp = (if (halfWave1 > 0) 1.0 else 0.0) + (if (halfWave2 > 0) -1.0 else 0.0)
            audioQueue.emitTone(SOUND_CHANNEL, 0.0, amp, totalCycles)
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    private fun initRegisters() {
        pc = 0
        cy = 0
        sp = 0

        mbe = 0
        mbs = 0
        rbe = 0
        rbs = 0
        sbs = 0
        tmod2h = 0xFF
        wdtm = 0
        bt = 0
        btm = 0
        ist = 0
        sk = 0
        scc = 0

        wml = 0
        wmh = 0

        tm0l = 0
        tm0h = 0
        t0 = 0
        tmod0 = 0xFF

        ime = 0
        ips = 0
        pccMode = 0
        pccClock = 0
        im0 = 0
        im1 = 0
        im2 = 0
        inta = 0
        intc = 0
        inte = 0
        intf = 0
        intg = 0
        inth = 0

        portIn0.fill(0)
        portIn1.fill(0)
        portOutLatch.fill(0)

        poga = 0
        pogb = 0
        pm3 = 0
        pm6 = 0

        ram.fill(0)
        updateCpuClockDiv()
    }

    private fun internalReset() {
        initRegisters()
        goVector(0)
    }

    override fun reset() {
        soundToggle(0, 0)
        instrCounter = 0L
        basicTimerCounter = 0.0
        t0TimerCounter = 0.0
        watchTimerCounter = 0.0
        cycleCarry = 0.0
        internalReset()
        matrixInput.clearPressed()
        audioQueue.clear()
    }

    private fun updateCpuClockDiv() {
        cpuClockDiv = if ((scc and M_SCC_SUB_CLOCK) != 0) {
            subClockDiv
        } else {
            MAIN_CLOCK_DIV[pccClock and 0x3].toDouble()
        }
    }

    // --- Port helpers ---

    private fun getIoPort0(): Int =
        (portIn0[PORT_0].inv() and (portIn1[PORT_0] or (if ((poga and 0x1) != 0) 15 else 0))) and 0xF

    private fun getIoPort1(): Int =
        (portIn0[PORT_1].inv() and (portIn1[PORT_1] or (if ((poga and 0x2) != 0) 15 else 0))) and 0xF

    private fun getIoPort2(): Int =
        (portIn0[PORT_2].inv() and (portIn1[PORT_2] or (if ((poga and 0x4) != 0) 15 else 0))) and 0xF

    private fun getIoPort3(): Int {
        val ext = (portIn0[PORT_3].inv() and (portIn1[PORT_3] or (if ((poga and 0x8) != 0) 15 else 0))) and 0xF
        return ((ext and pm3.inv()) or (portOutLatch[PORT_3] and pm3)) and 0xF
    }

    private fun getIoPort5(): Int =
        (portIn0[PORT_5].inv() and portIn1[PORT_5]) and 0xF

    private fun getIoPort6(): Int {
        val ext = (portIn0[PORT_6].inv() and (portIn1[PORT_6] or (if ((poga and 0x32) != 0) 15 else 0))) and 0xF
        return ((ext and pm6.inv()) or (portOutLatch[PORT_6] and pm6)) and 0xF
    }

    private fun getIoPort8(): Int =
        (portIn0[PORT_8].inv() and (portIn1[PORT_8] or (if ((pogb and 0x1) != 0) 15 else 0))) and 0xF

    private fun getIoPort9(): Int =
        (portIn0[PORT_9].inv() and (portIn1[PORT_9] or (if ((pogb and 0x2) != 0) 15 else 0))) and 0xF

    private fun notifyPortOutput(port: Int, value: Int) {
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(port, value)
        }
        if (directConnections.isNotEmpty()) {
            for (i in directConnections.indices) {
                val dc = directConnections[i]
                if (dc.outputPort == port) {
                    val lvl = if ((value and dc.outputMask) != 0) 1 else 0
                    pinHandler(dc.inputPort, dc.inputMask, lvl)
                }
            }
        }
    }

    // --- I/O Register Read / Write ---

    private fun readIo(addr: Int): Int = when (addr) {
        0xF80 -> sp and 0xF
        0xF81 -> (sp ushr 4) and 0xF
        0xF82 -> rbs
        0xF83 -> mbs
        0xF84 -> sbs
        0xF86 -> bt and 0xF
        0xF87 -> (bt ushr 4) and 0xF
        0xF88 -> tmod2h and 0xF
        0xF89 -> (tmod2h ushr 4) and 0xF
        0xF98 -> wml
        0xF99 -> wmh
        0xFA0 -> tm0l
        0xFA1 -> tm0h
        0xFA4 -> t0 and 0xF
        0xFA5 -> (t0 ushr 4) and 0xF
        0xFA6 -> tmod0 and 0xF
        0xFA7 -> (tmod0 ushr 4) and 0xF
        0xFB0 -> (ist shl 2) or (mbe shl 1) or rbe
        0xFB1 -> (cy shl 3) or sk
        0xFB2 -> (ime shl 3) or ips
        0xFB3 -> (pccMode shl 2) or pccClock
        0xFB4 -> im0
        0xFB5 -> im1
        0xFB6 -> im2
        0xFB7 -> scc
        0xFB8 -> inta
        0xFBA -> intc
        0xFBC -> inte
        0xFBD -> intf
        0xFBE -> intg
        0xFBF -> inth
        0xFDC -> poga and 0xF
        0xFDD -> (poga ushr 4) and 0xF
        0xFE8 -> pm3
        0xFE9 -> pm6
        0xFF0 -> getIoPort0()
        0xFF1 -> getIoPort1()
        0xFF2 -> getIoPort2()
        0xFF3 -> getIoPort3()
        0xFF5 -> getIoPort5()
        0xFF6 -> getIoPort6()
        0xFF8 -> getIoPort8()
        0xFF9 -> getIoPort9()
        else -> 0
    }

    private fun writeIo(addr: Int, rawValue: Int) {
        val value = rawValue and 0xF
        when (addr) {
            0xF80 -> sp = (sp and 0xF0) or value
            0xF81 -> sp = (sp and 0x0F) or (value shl 4)
            0xF84 -> sbs = value
            0xF85 -> {
                btm = value and 0x7
                if ((value and 0x8) != 0) {
                    inta = inta and IOM_INTA_IRQBT.inv()
                    bt = 0
                }
            }
            0xF88 -> tmod2h = (tmod2h and 0xF0) or value
            0xF89 -> tmod2h = (tmod2h and 0x0F) or (value shl 4)
            0xF8B -> wdtm = (value ushr 3) and 0x1
            0xF98 -> wml = value
            0xF99 -> wmh = value and 0xB
            0xFA0 -> {
                tm0l = value and 0xC
                if ((value and IOM_TM0l_START) != 0) {
                    inte = inte and IOM_INTE_IRQT0.inv()
                    t0 = 0
                }
            }
            0xFA1 -> tm0h = value and 0x7
            0xFA6 -> tmod0 = (tmod0 and 0xF0) or value
            0xFA7 -> tmod0 = (tmod0 and 0x0F) or (value shl 4)
            0xFB0 -> {
                ist = (value ushr 2) and 0x3
                mbe = (value ushr 1) and 0x1
                rbe = value and 0x1
            }
            0xFB1 -> {
                cy = (value ushr 3) and 0x1
                sk = value and 0x7
            }
            0xFB2 -> {
                ime = (value ushr 3) and 0x1
                ips = value and 0x7
            }
            0xFB3 -> {
                pccMode = (value ushr 2) and 0x3
                pccClock = value and 0x3
                updateCpuClockDiv()
            }
            0xFB4 -> im0 = value
            0xFB5 -> im1 = value and 0x1
            0xFB6 -> im2 = value and 0x3
            0xFB7 -> {
                scc = value and 0x9
                updateCpuClockDiv()
            }
            0xFB8 -> inta = value
            0xFBA -> intc = value
            0xFBC -> inte = value
            0xFBD -> intf = value
            0xFBE -> intg = value
            0xFBF -> inth = value
            0xFDC -> poga = (poga and 0xF0) or value
            0xFDD -> poga = (poga and 0x0F) or (value shl 4)
            0xFE8 -> pm3 = value
            0xFE9 -> pm6 = value
            0xFF2 -> {
                portOutLatch[PORT_2] = value
                notifyPortOutput(PORT_2, value)
            }
            0xFF3 -> {
                portOutLatch[PORT_3] = value
                soundToggle(value and 0x8, 0)
                notifyPortOutput(PORT_3, value)
            }
            0xFF5 -> {
                portOutLatch[PORT_5] = value
                notifyPortOutput(PORT_5, value)
            }
            0xFF6 -> {
                portOutLatch[PORT_6] = value
                notifyPortOutput(PORT_6, value)
            }
            0xFF8 -> {
                portOutLatch[PORT_8] = value
                notifyPortOutput(PORT_8, value)
            }
            0xFF9 -> {
                portOutLatch[PORT_9] = value
                notifyPortOutput(PORT_9, value)
            }
        }
    }

    // --- Input / Pin handling ---

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port !in 0 until PORT_COUNT) return
        val m = mask and 0xF
        val lvlIdx = if (level > 0) 1 else 0
        when (port) {
            PORT_1 -> {
                val prevPort = getIoPort1()
                portIn0[PORT_1] = portIn0[PORT_1] and m.inv()
                portIn1[PORT_1] = portIn1[PORT_1] and m.inv()
                if (level >= 0) {
                    if (lvlIdx == 0) portIn0[PORT_1] = portIn0[PORT_1] or m
                    else portIn1[PORT_1] = portIn1[PORT_1] or m
                }
                val newPort = getIoPort1()
                if (prevPort != newPort) {
                    if ((m and 0x2) != 0 && im1 != ((newPort ushr 1) and 0x1)) {
                        intg = intg or IOM_INTG_IRQ1
                    }
                    if ((m and 0x1) != 0 && im0 != M_IM0_IGNORED &&
                        (((im0 and M_IM0_FALLING_EDGE) != level) || ((im0 and M_IM0_ANY_EDGE) != 0))
                    ) {
                        intg = intg or IOM_INTG_IRQ0
                    }
                }
            }
            PORT_6 -> {
                val prevPort = getIoPort6()
                portIn0[PORT_6] = portIn0[PORT_6] and m.inv()
                portIn1[PORT_6] = portIn1[PORT_6] and m.inv()
                if (level >= 0) {
                    if (lvlIdx == 0) portIn0[PORT_6] = portIn0[PORT_6] or m
                    else portIn1[PORT_6] = portIn1[PORT_6] or m
                }
                if (level == 0 && prevPort != getIoPort6() &&
                    (pm6 and m) == PORT_MODE_INPUT &&
                    (im2 == M_IM2_KR0TOKR3 || (im2 == M_IM2_KR2KR3 && (m and 0xC) != 0))
                ) {
                    inth = inth or IOM_INTH_IRQ2
                }
            }
            else -> {
                portIn0[port] = portIn0[port] and m.inv()
                portIn1[port] = portIn1[port] and m.inv()
                if (level >= 0) {
                    if (lvlIdx == 0) portIn0[port] = portIn0[port] or m
                    else portIn1[port] = portIn1[port] or m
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

    // --- Timers & Interrupts ---

    private fun processBasicTimer(execCycles: Double) {
        basicTimerCounter -= execCycles
        while (basicTimerCounter <= 0.0) {
            basicTimerCounter += BASIC_TIMER_DIV[btm and 0x7].toDouble()
            bt = (bt + 1) and 0xFF
            if (bt == 0 && wdtm == 0) {
                inta = inta or IOM_INTA_IRQBT
            }
        }
    }

    private fun processT0Timer(execCycles: Double) {
        val div = TIMER_T0_DIV[tm0h and 0x7]
        if (div > 0 && (tm0l and M_TM0l_COUNT) != 0) {
            t0TimerCounter -= execCycles
            while (t0TimerCounter <= 0.0) {
                t0TimerCounter += div.toDouble()
                t0 = (t0 + 1) and 0xFF
                if (t0 == tmod0) {
                    inte = inte or IOM_INTE_IRQT0
                    t0 = 0
                }
            }
        }
    }

    private fun processWatchTimer(execCycles: Double) {
        if ((wml and M_WMl_WATCH_ENABLE) != 0) {
            watchTimerCounter -= execCycles
            val fastIdx = if ((wml and M_WMl_WATCH_FAST_MODE) != 0) 1 else 0
            val step = if ((wml and M_WMl_SUB_CLOCK) != 0) {
                WATCH_TIMER_DIV[fastIdx].toDouble() * subClockDiv
            } else {
                (WATCH_TIMER_DIV[fastIdx] * WATCH_TIMER_MAIN_CLOCK_DIV).toDouble()
            }
            while (watchTimerCounter <= 0.0) {
                watchTimerCounter += step
                intc = intc or IOM_INTC_IRQW
            }
        } else {
            watchTimerCounter = 0.0
        }
    }

    private fun goVector(addr: Int) {
        val vector = readRomWord(addr)
        mbe = (vector ushr 15) and 0x1
        rbe = (vector ushr 14) and 0x1
        pc = vector and romGetMask
    }

    private fun interrupt(irqN: Int) {
        val vectorAddr = irqN shl 1
        stackPush((cy shl 3) or sk)
        stackPush((ist shl 2) or (mbe shl 1) or rbe)
        stackPush((pc ushr 4) and 0xF)
        stackPush(pc and 0xF)
        stackPush((mbe shl 3) or (rbe shl 2) or ((pc ushr 12) and 0x1))
        stackPush((pc ushr 8) and 0xF)
        goVector(vectorAddr)
        ist = (ist + 1) and 0x3
        when (irqN) {
            VRQ_INTBT -> {
                if ((inta and IOM_INTA_IEBT) == 0) {
                    inta = inta and IOM_INTA_IRQ4.inv()
                } else if ((inta and IOM_INTA_IE4) == 0) {
                    inta = inta and IOM_INTA_IRQBT.inv()
                }
            }
            VRQ_INTT0 -> inte = inte and IOM_INTE_IRQT0.inv()
            VRQ_INT0 -> intg = intg and IOM_INTG_IRQ0.inv()
            VRQ_INT1 -> intg = intg and IOM_INTG_IRQ1.inv()
        }
    }

    private fun getInterruptVector(): Int {
        var irqN = 0
        if ((inte and IOM_INTE_IET0) != 0 && (inte and IOM_INTE_IRQT0) != 0) {
            if (VRQ_INTT0 == ips && ist <= 1) return VRQ_INTT0
            else if (ist == 0) irqN = VRQ_INTT0
        }
        if ((intg and IOM_INTG_IE1) != 0 && (intg and IOM_INTG_IRQ1) != 0) {
            if (VRQ_INT1 == ips && ist <= 1) return VRQ_INT1
            else if (ist == 0) irqN = VRQ_INT1
        }
        if ((intg and IOM_INTG_IE0) != 0 && (intg and IOM_INTG_IRQ0) != 0) {
            if (VRQ_INT0 == ips && ist <= 1) return VRQ_INT0
            else if (ist == 0) irqN = VRQ_INT0
        }
        if ((inta and IOM_INTA_IE4) != 0 && (inta and IOM_INTA_IRQ4) != 0) {
            if (VRQ_INT4 == ips && ist <= 1) return VRQ_INT4
            else if (ist == 0) irqN = VRQ_INT4
        }
        if ((inta and IOM_INTA_IEBT) != 0 && (inta and IOM_INTA_IRQBT) != 0) {
            if (VRQ_INTBT == ips && ist <= 1) return VRQ_INTBT
            else if (ist == 0) irqN = VRQ_INTBT
        }
        return irqN
    }

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry
        while (remaining > 0.0) {
            var execCycles = cpuClockDiv
            if (pccMode == PCC_MODE_NORMAL) {
                val b = readRomByte(pc)
                val bytesCount = INSTR_SIZE[b]
                val opcode = if (bytesCount == 1) b else readRomBytes(pc, bytesCount)
                pc += bytesCount
                val mult = executeMain(b, opcode)
                execCycles *= mult.toDouble()
                instrCounter++
            } else if (
                ((intc and IOM_INTC_IRQW) != 0 && (intc and IOM_INTC_IEW) != 0) ||
                ((inth and IOM_INTH_IRQ2) != 0 && (inth and IOM_INTH_IE2) != 0) ||
                ((intg and IOM_INTG_IRQ0) != 0 && (intg and IOM_INTG_IE0) != 0 && (im0 and M_IM0_NOISE_ELIM_DISABLE) != 0) ||
                ((intg and IOM_INTG_IRQ1) != 0 && (intg and IOM_INTG_IE1) != 0) ||
                ((inte and IOM_INTE_IET0) != 0 && (inte and IOM_INTE_IRQT0) != 0) ||
                ((inta and IOM_INTA_IEBT) != 0 && (inta and IOM_INTA_IRQBT) != 0)
            ) {
                pccMode = PCC_MODE_NORMAL
            }

            if (pccMode != PCC_MODE_STOP) {
                processWatchTimer(execCycles)
                if ((scc and M_SCC_MAIN_CLOCK_STOP) == 0) {
                    processBasicTimer(execCycles)
                    processT0Timer(execCycles)
                }
            }

            if (ime != 0) {
                val irqN = getInterruptVector()
                if (irqN > 0) {
                    interrupt(irqN)
                }
            }

            val step = if (execCycles > 0.0) execCycles else cpuClockDiv.coerceAtLeast(1.0)
            totalCycles += step
            remaining -= step
        }
        cycleCarry = -remaining
    }

    // --- Memory & Register Helpers ---

    private fun getMem(addr: Int): Int {
        val mb = if (mbe != 0 || addr < 0x80) mbe * mbs else 15
        return if (mb != 15) {
            ram[(mb shl 8) + addr].toInt() and 0xF
        } else {
            readIo((mb shl 8) + addr)
        }
    }

    private fun setMem(addr: Int, value: Int) {
        val mb = if (mbe != 0 || addr < 0x80) mbe * mbs else 15
        if (mb != 15) {
            ram[(mb shl 8) + addr] = (value and 0xF).toByte()
        } else {
            writeIo((mb shl 8) + addr, value)
        }
    }

    private fun getAhl(): Int {
        val mb = mbe * mbs
        val addr = (mb shl 8) + getRp(RPE_HL)
        return if (mb != 15) ram[addr].toInt() and 0xF else readIo(addr)
    }

    private fun setAhl(value: Int) {
        val mb = mbe * mbs
        val addr = (mb shl 8) + getRp(RPE_HL)
        if (mb != 15) {
            ram[addr] = (value and 0xF).toByte()
        } else {
            writeIo(addr, value)
        }
    }

    private fun getAhlByte(): Int {
        val mb = mbe * mbs
        val addr = (mb shl 8) + getRp(RPE_HL)
        return if (mb != 15) {
            ((ram[(addr + 1) and 0xFFF].toInt() and 0xF) shl 4) or (ram[addr].toInt() and 0xF)
        } else {
            (readIo(addr + 1) shl 4) or readIo(addr)
        }
    }

    private fun setAhlByte(value: Int) {
        val mb = mbe * mbs
        val addr = (mb shl 8) + getRp(RPE_HL)
        if (mb != 15) {
            ram[addr] = (value and 0xF).toByte()
            ram[(addr + 1) and 0xFFF] = ((value ushr 4) and 0xF).toByte()
        } else {
            writeIo(addr, value and 0xF)
            writeIo(addr + 1, (value ushr 4) and 0xF)
        }
    }

    private fun getHmem(opcode: Int): Int {
        val addr = (getReg(REG_H) shl 4) or (opcode and 0xF)
        val mb = mbe * mbs
        return if (mb != 15) ram[(mb shl 8) + addr].toInt() and 0xF else readIo((mb shl 8) + addr)
    }

    private fun setHmem(opcode: Int, value: Int) {
        val addr = (getReg(REG_H) shl 4) or (opcode and 0xF)
        val mb = mbe * mbs
        if (mb != 15) {
            ram[(mb shl 8) + addr] = (value and 0xF).toByte()
        } else {
            writeIo((mb shl 8) + addr, value)
        }
    }

    private fun getPmeml(opcode: Int): Int {
        val addr = 0xFC0 or ((opcode and 0xF) shl 2) or (getReg(REG_L) ushr 2)
        return readIo(addr)
    }

    private fun setPmeml(opcode: Int, value: Int) {
        val addr = 0xFC0 or ((opcode and 0xF) shl 2) or (getReg(REG_L) ushr 2)
        writeIo(addr, value)
    }

    private fun getFmem(opcode: Int): Int {
        val addr = 0xFB0 or (opcode and 0b01001111)
        return readIo(addr)
    }

    private fun setFmem(opcode: Int, value: Int) {
        val addr = 0xFB0 or (opcode and 0b01001111)
        writeIo(addr, value)
    }

    private fun getReg(reg: Int): Int = ram[rbe * rbs * 8 + reg].toInt() and 0xF

    private fun setReg(reg: Int, value: Int) {
        ram[rbe * rbs * 8 + reg] = (value and 0xF).toByte()
    }

    private fun getRp(rp: Int): Int {
        val rpOffset = (rbe * rbs * 8 + (rp and 0x6)) xor ((rp and 0x1) shl 3)
        return ((ram[rpOffset + 1].toInt() and 0xF) shl 4) or (ram[rpOffset].toInt() and 0xF)
    }

    private fun setRp(rp: Int, value: Int) {
        val rpOffset = (rbe * rbs * 8 + (rp and 0x6)) xor ((rp and 0x1) shl 3)
        ram[rpOffset] = (value and 0xF).toByte()
        ram[rpOffset + 1] = ((value ushr 4) and 0xF).toByte()
    }

    private fun stackPush(value: Int) {
        sp = (sp - 1) and 0xFF
        val idx = ((sbs and 0x1) shl 8) + sp
        ram[idx] = (value and 0xF).toByte()
    }

    private fun stackPushByte(value: Int) {
        sp = (sp - 1) and 0xFF
        ram[((sbs and 0x1) shl 8) + sp] = ((value ushr 4) and 0xF).toByte()
        sp = (sp - 1) and 0xFF
        ram[((sbs and 0x1) shl 8) + sp] = (value and 0xF).toByte()
    }

    private fun stackPop(): Int {
        val idx = ((sbs and 0x1) shl 8) + sp
        sp = (sp + 1) and 0xFF
        return ram[idx].toInt() and 0xF
    }

    private fun stackPopByte(): Int {
        val bank = (sbs and 0x1) shl 8
        val spl = bank + sp
        val sph = bank + ((sp + 1) and 0xFF)
        sp = (sp + 2) and 0xFF
        return ((ram[sph].toInt() and 0xF) shl 4) or (ram[spl].toInt() and 0xF)
    }

    private fun skipNext(): Int {
        val b = readRomByte(pc)
        val byteCount = INSTR_SIZE[b]
        pc += byteCount
        return if (byteCount < 3) 1 else 2
    }

    // --- Instruction Execution ---

    private fun executeMain(byte: Int, opcode: Int): Int = when (byte) {
        in 0x00..0x0F -> { // BR raddr
            pc += opcode
            8
        }
        in 0x10..0x3F -> { // GETI taddr
            val taddr = opcode shl 1
            val b0 = readRomByte(taddr)
            val bytesCount = INSTR_SIZE[b0]
            var execTime = 1
            if (bytesCount == 1) {
                if ((b0 and 0xC0) == 0) {
                    pc = readRomWord(taddr) and romGetMask
                    3
                } else {
                    execTime += executeMain(b0, b0)
                    val b1 = readRomByte(taddr + 1)
                    execTime += executeMain(b1, b1)
                    execTime
                }
            } else {
                val op = readRomBytes(taddr, bytesCount)
                execTime + executeMain(b0, op)
            }
        }
        in 0x40..0x47 -> { // CALLF faddr
            stackPush((pc ushr 4) and 0xF)
            stackPush(pc and 0xF)
            stackPush((mbe shl 3) or (rbe shl 2) or ((pc ushr 12) and 0x3))
            stackPush((pc ushr 8) and 0xF)
            pc = opcode and 0x7FF and romGetMask
            2
        }
        0x48, 0x4A, 0x4C, 0x4E -> { // POP rp
            setRp(opcode and 0x6, stackPopByte())
            1
        }
        0x49, 0x4B, 0x4D, 0x4F -> { // PUSH rp
            stackPushByte(getRp(opcode and 0x6))
            1
        }
        in 0x50..0x5F -> { // BRCB caddr
            pc = ((pc and 0xF000) or (opcode and 0xFFF)) and romGetMask
            2
        }
        in 0x60..0x6F -> { // ADDS A, #n4
            val newA = getReg(REG_A) + (opcode and 0xF)
            setReg(REG_A, newA and 0xF)
            if (newA > 15) 1 + skipNext() else 1
        }
        in 0x70..0x7F -> { // MOV A, #n4 (string effect)
            setReg(REG_A, opcode and 0xF)
            var cycleCount = 1
            var next = readRomByte(pc)
            while ((next ushr 4) == 0b0111 || next == 0b10001001) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0x80 -> { // SKE A, @HL
            if (getReg(REG_A) == getAhl()) 1 + skipNext() else 1
        }
        0x82 -> { // INCS mem
            val d = opcode and 0xFF
            val v = (getMem(d) + 1) and 0xF
            setMem(d, v)
            if (v == 0) 2 + skipNext() else 2
        }
        0x84, 0x94, 0xA4, 0xB4 -> { // CLR1 mem.bit
            val d = opcode and 0xFF
            setMem(d, getMem(d) and (1 shl ((opcode ushr 12) and 0x3)).inv())
            2
        }
        0x85, 0x95, 0xA5, 0xB5 -> { // SET1 mem.bit
            val d = opcode and 0xFF
            setMem(d, getMem(d) or (1 shl ((opcode ushr 12) and 0x3)))
            2
        }
        0x86, 0x96, 0xA6, 0xB6 -> { // SKF mem.bit
            if ((getMem(opcode and 0xFF) and (1 shl ((opcode ushr 12) and 0x3))) == 0) 2 + skipNext() else 2
        }
        0x87, 0x97, 0xA7, 0xB7 -> { // SKT mem.bit
            if ((getMem(opcode and 0xFF) and (1 shl ((opcode ushr 12) and 0x3))) != 0) 2 + skipNext() else 2
        }
        0x89 -> { // MOV XA, #n8 (string effect)
            setRp(RPE_XA, opcode and 0xFF)
            var cycleCount = 2
            var next = readRomByte(pc)
            while ((next ushr 4) == 0b0111 || next == 0b10001001) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0x8A, 0x8C, 0x8E -> { // INCS rp1
            val newRp = (getRp(opcode and 0x6) + 1) and 0xFF
            setRp(opcode and 0x6, newRp)
            if (newRp == 0) 1 + skipNext() else 1
        }
        0x8B -> { // MOV HL, #n8 (string effect)
            setRp(RPE_HL, opcode and 0xFF)
            var cycleCount = 2
            var next = readRomByte(pc)
            while (next == 0b10001011) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0x8D -> { // MOV DE, #n8
            setRp(RPE_DE, opcode and 0xFF)
            2
        }
        0x8F -> { // MOV BC, #n8
            setRp(RPE_BC, opcode and 0xFF)
            2
        }
        0x90 -> { // AND A, @HL
            setReg(REG_A, getReg(REG_A) and getAhl())
            1
        }
        0x92 -> { // MOV mem, XA
            val d = opcode and 0xFF
            setMem(d, getReg(REG_A))
            setMem(d + 1, getReg(REG_X))
            2
        }
        0x93 -> { // MOV mem, A
            setMem(opcode and 0xFF, getReg(REG_A))
            2
        }
        0x98 -> { // RORC A
            val a = getReg(REG_A)
            val newCy = a and 0x1
            setReg(REG_A, (a ushr 1) or (cy shl 3))
            cy = newCy
            1
        }
        0x99 -> execute99(opcode)
        0x9A -> execute9A(opcode)
        0x9B -> execute9B(opcode)
        0x9C -> execute9C(opcode)
        0x9D -> execute9D(opcode)
        0x9F -> execute9F(opcode)
        0xA0 -> { // OR A, @HL
            setReg(REG_A, getReg(REG_A) or getAhl())
            1
        }
        0xA2 -> { // MOV XA, mem
            val d = opcode and 0xFE
            setReg(REG_A, getMem(d))
            setReg(REG_X, getMem(d + 1))
            2
        }
        0xA3 -> { // MOV A, mem
            setReg(REG_A, getMem(opcode and 0xFF))
            2
        }
        0xA8 -> { // SUBS A, @HL
            val newA = getReg(REG_A) - getAhl()
            setReg(REG_A, newA and 0xF)
            if (newA < 0) 1 + skipNext() else 1
        }
        0xA9 -> { // ADDC A, @HL
            val newA = getReg(REG_A) + getAhl() + cy
            setReg(REG_A, newA and 0xF)
            cy = if (newA > 15) 1 else 0
            val next = readRomByte(pc)
            if ((next ushr 4) == 0b0110) {
                if (cy != 0) {
                    1 + skipNext()
                } else {
                    pc += 1
                    setReg(REG_A, (getReg(REG_A) + (next and 0xF)) and 0xF)
                    2
                }
            } else 1
        }
        0xAA -> executeAA(opcode)
        0xAB -> executeAB(opcode)
        0xAC -> executeAC(opcode)
        0xAE -> executeAE(opcode)
        0xB0 -> { // XOR A, @HL
            setReg(REG_A, getReg(REG_A) xor getAhl())
            1
        }
        0xB2 -> { // XCH XA, mem
            val d = opcode and 0xFE
            val bufA = getReg(REG_A)
            val bufX = getReg(REG_X)
            setReg(REG_A, getMem(d))
            setReg(REG_X, getMem(d + 1))
            setMem(d, bufA)
            setMem(d + 1, bufX)
            2
        }
        0xB3 -> { // XCH A, mem
            val d = opcode and 0xFF
            val bufA = getReg(REG_A)
            setReg(REG_A, getMem(d))
            setMem(d, bufA)
            2
        }
        0xB8 -> { // SUBC A, @HL
            val newA = getReg(REG_A) - getAhl() - cy
            setReg(REG_A, newA and 0xF)
            cy = if (newA < 0) 1 else 0
            val next = readRomByte(pc)
            if ((next ushr 4) == 0b0110) {
                if (cy != 0) {
                    pc += 1
                    setReg(REG_A, (getReg(REG_A) + (next and 0xF)) and 0xF)
                    2
                } else {
                    1 + skipNext()
                }
            } else 1
        }
        0xB9 -> { // ADDS XA, #n8
            val newXa = getRp(RPE_XA) + (opcode and 0xFF)
            setRp(RPE_XA, newXa and 0xFF)
            if (newXa > 255) 2 + skipNext() else 2
        }
        0xBC -> executeBC(opcode)
        0xBD -> executeBD(opcode)
        0xBE -> executeBE(opcode)
        0xBF -> executeBF(opcode)
        in 0xC0..0xC7 -> { // INCS reg
            val reg = opcode and 0x7
            val v = (getReg(reg) + 1) and 0xF
            setReg(reg, v)
            if (v == 0) 1 + skipNext() else 1
        }
        in 0xC8..0xCF -> { // DECS reg
            val reg = opcode and 0x7
            val v = (getReg(reg) - 1) and 0xF
            setReg(reg, v)
            if (v == 0xF) 1 + skipNext() else 1
        }
        0xD0 -> { // MOVT XA, @PC+XA
            val addr = (pc and 0xFF00) or getRp(RPE_XA)
            setRp(RPE_XA, readRomByte(addr))
            3
        }
        0xD1 -> { // MOVT XA, @BC+XA
            val addr = (getRp(RPE_BC) shl 8) or getRp(RPE_XA)
            setRp(RPE_XA, readRomByte(addr))
            3
        }
        0xD2 -> { // ADDS A, @HL
            val newA = getReg(REG_A) + getAhl()
            setReg(REG_A, newA and 0xF)
            if (newA > 15) 1 + skipNext() else 1
        }
        0xD4 -> { // MOVT XA, @PC+DE
            val addr = (pc and 0xFF00) or getRp(RPE_DE)
            setRp(RPE_XA, readRomByte(addr))
            3
        }
        0xD5 -> { // MOVT XA, @BC+DE
            val addr = (getRp(RPE_BC) shl 8) or getRp(RPE_DE)
            setRp(RPE_XA, readRomByte(addr))
            3
        }
        0xD6 -> { // NOT1 CY
            cy = cy xor 1
            1
        }
        0xD7 -> { // SKT CY
            if (cy != 0) 1 + skipNext() else 1
        }
        in 0xD8..0xDF -> { // XCH A, reg1
            val reg = opcode and 0x7
            val bufA = getReg(REG_A)
            setReg(REG_A, getReg(reg))
            setReg(reg, bufA)
            1
        }
        0xE0 -> { // RETS
            pc = stackPop() shl 8
            val sv = stackPop()
            pc = pc or ((sv shl 12) and 0x1000)
            mbe = (sv ushr 3) and 0x1
            rbe = (sv ushr 2) and 0x1
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            pc = pc and romGetMask
            3 + skipNext()
        }
        0xE1 -> { // MOV A, @HL
            setReg(REG_A, getAhl())
            1
        }
        0xE2 -> { // MOV A, @HL+
            setReg(REG_A, getAhl())
            val newL = (getReg(REG_L) + 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0) 2 + skipNext() else 1
        }
        0xE3 -> { // MOV A, @HL-
            setReg(REG_A, getAhl())
            val newL = (getReg(REG_L) - 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0xF) 2 + skipNext() else 1
        }
        0xE4 -> { // MOV A, @DE
            setReg(REG_A, ram[getRp(RPE_DE)].toInt() and 0xF)
            1
        }
        0xE5 -> { // MOV A, @DL
            val dl = (getReg(REG_D) shl 4) or getReg(REG_L)
            setReg(REG_A, ram[dl].toInt() and 0xF)
            1
        }
        0xE6 -> { cy = 0; 1 }
        0xE7 -> { cy = 1; 1 }
        0xE8 -> { // MOV @HL, A
            setAhl(getReg(REG_A))
            1
        }
        0xE9 -> { // XCH A, @HL
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            1
        }
        0xEA -> { // XCH A, @HL+
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            val newL = (getReg(REG_L) + 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0) 2 + skipNext() else 1
        }
        0xEB -> { // XCH A, @HL-
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            val newL = (getReg(REG_L) - 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0xF) 2 + skipNext() else 1
        }
        0xEC -> { // XCH A, @DE
            val de = getRp(RPE_DE)
            val bufA = getReg(REG_A)
            setReg(REG_A, ram[de].toInt() and 0xF)
            ram[de] = (bufA and 0xF).toByte()
            1
        }
        0xED -> { // XCH A, @DL
            val dl = (getReg(REG_D) shl 4) or getReg(REG_L)
            val bufA = getReg(REG_A)
            setReg(REG_A, ram[dl].toInt() and 0xF)
            ram[dl] = (bufA and 0xF).toByte()
            1
        }
        0xEE -> { // RET
            pc = stackPop() shl 8
            val sv = stackPop()
            pc = pc or ((sv shl 12) and 0x1000)
            mbe = (sv ushr 3) and 0x1
            rbe = (sv ushr 2) and 0x1
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            pc = pc and romGetMask
            3
        }
        0xEF -> { // RETI
            pc = stackPop() shl 8
            var sv = stackPop()
            pc = pc or ((sv shl 12) and 0x1000)
            mbe = (sv ushr 3) and 0x1
            rbe = (sv ushr 2) and 0x1
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            sv = stackPop()
            ist = (sv ushr 2) and 0x3
            mbe = (sv ushr 1) and 0x1
            rbe = sv and 0x1
            sv = stackPop()
            cy = (sv ushr 3) and 0x1
            sk = sv and 0x7
            pc = pc and romGetMask
            3
        }
        in 0xF0..0xFF -> { // BR -raddr
            pc -= (16 - (opcode and 0xF))
            8
        }
        else -> 0
    }

    private fun execute99(opcode: Int): Int = when (val sub = opcode and 0x7F) {
        0x00 -> { // BR PCXA
            pc = ((pc and 0xFF00) or (getReg(REG_X) shl 4) or getReg(REG_A)) and romGetMask
            3
        }
        0x01 -> { // BR BCXA
            pc = ((getReg(REG_B) shl 12) or (getReg(REG_C) shl 8) or (getReg(REG_X) shl 4) or getReg(REG_A)) and romGetMask
            3
        }
        0x02 -> { // INCS @HL
            val v = (getAhl() + 1) and 0xF
            setAhl(v)
            if (v == 0) 2 + skipNext() else 2
        }
        0x04 -> { // BR PCDE
            pc = ((pc and 0xFF00) or (getReg(REG_D) shl 4) or getReg(REG_E)) and romGetMask
            3
        }
        0x05 -> { // BR BCDE
            pc = ((getReg(REG_B) shl 12) or (getReg(REG_C) shl 8) or (getReg(REG_D) shl 4) or getReg(REG_E)) and romGetMask
            3
        }
        0x06 -> { // POP BS
            rbs = stackPop() and 0x3
            mbs = stackPop() and 0xF
            2
        }
        0x07 -> { // PUSH BS
            stackPush(mbs)
            stackPush(rbs)
            2
        }
        in 0x08..0x0F -> { // SKE A, reg
            if (getReg(REG_A) == getReg(sub and 0x7)) 2 + skipNext() else 2
        }
        in 0x10..0x1F -> { // SEL MBn
            mbs = sub and 0xF
            2
        }
        in 0x20..0x23 -> { // SEL RBn
            rbs = sub and 0x3
            2
        }
        in 0x30..0x3F -> { // AND A, #n4
            setReg(REG_A, getReg(REG_A) and (sub and 0xF))
            2
        }
        in 0x40..0x4F -> { // OR A, #n4
            setReg(REG_A, (getReg(REG_A) or (sub and 0xF)) and 0xF)
            2
        }
        in 0x50..0x5F -> { // XOR A, #n4
            setReg(REG_A, (getReg(REG_A) xor (sub and 0xF)) and 0xF)
            2
        }
        in 0x60..0x6F -> { // SKE @HL, #n4
            if (getAhl() == (sub and 0xF)) 2 + skipNext() else 2
        }
        in 0x70..0x77 -> { // MOV reg1, A
            setReg(sub and 0x7, getReg(REG_A))
            2
        }
        in 0x78..0x7F -> { // MOV A, reg
            setReg(REG_A, getReg(sub and 0x7))
            2
        }
        else -> 0
    }

    private fun execute9A(opcode: Int): Int {
        return if (((opcode ushr 3) and 0x1) == 0) { // SKE reg, #n4
            if (getReg(opcode and 0x7) == ((opcode ushr 4) and 0xF)) 2 + skipNext() else 2
        } else { // MOV reg1, #n4
            setReg(opcode and 0x7, (opcode ushr 4) and 0xF)
            2
        }
    }

    private fun execute9B(opcode: Int): Int { // MOV1 mem.bit, CY
        when ((opcode ushr 6) and 0x3) {
            0 -> {
                val b = (opcode ushr 4) and 0x3
                val m = getHmem(opcode)
                setHmem(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
            1 -> {
                val b = getReg(REG_L) and 0x3
                val m = getPmeml(opcode)
                setPmeml(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                val m = getFmem(opcode)
                setFmem(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
        }
        return 2
    }

    private fun execute9C(opcode: Int): Int { // CLR1
        when ((opcode ushr 6) and 0x3) {
            0 -> {
                val b = (opcode ushr 4) and 0x3
                setHmem(opcode, getHmem(opcode) and (1 shl b).inv())
            }
            1 -> {
                val b = getReg(REG_L) and 0x3
                setPmeml(opcode, getPmeml(opcode) and (1 shl b).inv())
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                setFmem(opcode, getFmem(opcode) and (1 shl b).inv())
            }
        }
        return 2
    }

    private fun execute9D(opcode: Int): Int { // SET1
        when ((opcode ushr 6) and 0x3) {
            0 -> {
                val b = (opcode ushr 4) and 0x3
                setHmem(opcode, getHmem(opcode) or (1 shl b))
            }
            1 -> {
                val b = getReg(REG_L) and 0x3
                setPmeml(opcode, getPmeml(opcode) or (1 shl b))
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                setFmem(opcode, getFmem(opcode) or (1 shl b))
            }
        }
        return 2
    }

    private fun execute9F(opcode: Int): Int { // SKTCLR
        return when ((opcode ushr 6) and 0x3) {
            0 -> {
                val b = (opcode ushr 4) and 0x3
                val m = getHmem(opcode)
                if ((m and (1 shl b)) != 0) {
                    setHmem(opcode, m and (1 shl b).inv())
                    2 + skipNext()
                } else 2
            }
            1 -> {
                val b = getReg(REG_L) and 0x3
                val m = getPmeml(opcode)
                if ((m and (1 shl b)) != 0) {
                    setPmeml(opcode, m and (1 shl b).inv())
                    2 + skipNext()
                } else 2
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                val m = getFmem(opcode)
                if ((m and (1 shl b)) != 0) {
                    setFmem(opcode, m and (1 shl b).inv())
                    2 + skipNext()
                } else 2
            }
        }
    }

    private fun executeAA(opcode: Int): Int = when (val sub = opcode and 0xFF) {
        0x10 -> { setAhlByte(getRp(RPE_XA)); 2 }
        0x11 -> {
            val xa = getRp(RPE_XA)
            setRp(RPE_XA, getAhlByte())
            setAhlByte(xa)
            2
        }
        0x18 -> { setRp(RPE_XA, getAhlByte()); 2 }
        0x19 -> { if (getRp(RPE_XA) == getAhlByte()) 2 + skipNext() else 2 }
        in 0x40..0x47 -> { // XCH XA, rpe
            val rpe = sub and 0x7
            val xa = getRp(RPE_XA)
            setRp(RPE_XA, getRp(rpe))
            setRp(rpe, xa)
            2
        }
        in 0x48..0x4F -> { // SKE XA, rpe
            if (getRp(RPE_XA) == getRp(sub and 0x7)) 2 + skipNext() else 2
        }
        in 0x50..0x57 -> { // MOV rpe1, XA
            setRp(sub and 0x7, getRp(RPE_XA))
            2
        }
        in 0x58..0x5F -> { // MOV XA, rpe
            setRp(RPE_XA, getRp(sub and 0x7))
            2
        }
        in 0x68..0x6F -> { // DECS rpe
            val rpe = sub and 0x7
            val v = (getRp(rpe) - 1) and 0xFF
            setRp(rpe, v)
            if (v == 0xFF) 2 + skipNext() else 2
        }
        in 0x90..0x97 -> { // AND rpe1, XA
            val rpe = sub and 0x7
            setRp(rpe, getRp(rpe) and getRp(RPE_XA))
            2
        }
        in 0x98..0x9F -> { // AND XA, rpe
            setRp(RPE_XA, getRp(sub and 0x7) and getRp(RPE_XA))
            2
        }
        in 0xA0..0xA7 -> { // OR rpe1, XA
            val rpe = sub and 0x7
            setRp(rpe, getRp(rpe) or getRp(RPE_XA))
            2
        }
        in 0xA8..0xAF -> { // OR XA, rpe
            setRp(RPE_XA, getRp(sub and 0x7) or getRp(RPE_XA))
            2
        }
        in 0xB0..0xB7 -> { // XOR rpe1, XA
            val rpe = sub and 0x7
            setRp(rpe, getRp(rpe) xor getRp(RPE_XA))
            2
        }
        in 0xB8..0xBF -> { // XOR XA, rpe
            setRp(RPE_XA, getRp(sub and 0x7) xor getRp(RPE_XA))
            2
        }
        in 0xC0..0xC7 -> { // ADDS rpe1, XA
            val rpe = sub and 0x7
            val v = getRp(rpe) + getRp(RPE_XA)
            setRp(rpe, v and 0xFF)
            if (v > 255) 2 + skipNext() else 2
        }
        in 0xC8..0xCF -> { // ADDS XA, rpe
            val v = getRp(sub and 0x7) + getRp(RPE_XA)
            setRp(RPE_XA, v and 0xFF)
            if (v > 255) 2 + skipNext() else 2
        }
        in 0xD0..0xD7 -> { // ADDC rpe1, XA
            val rpe = sub and 0x7
            val v = getRp(rpe) + getRp(RPE_XA) + cy
            setRp(rpe, v and 0xFF)
            cy = if (v > 255) 1 else 0
            2
        }
        in 0xD8..0xDF -> { // ADDC XA, rpe
            val v = getRp(sub and 0x7) + getRp(RPE_XA) + cy
            setRp(RPE_XA, v and 0xFF)
            cy = if (v > 255) 1 else 0
            2
        }
        in 0xE0..0xE7 -> { // SUBS rpe1, XA
            val rpe = sub and 0x7
            val v = getRp(rpe) - getRp(RPE_XA)
            setRp(rpe, v and 0xFF)
            if (v < 0) 2 + skipNext() else 2
        }
        in 0xE8..0xEF -> { // SUBS XA, rpe
            val v = getRp(RPE_XA) - getRp(sub and 0x7)
            setRp(RPE_XA, v and 0xFF)
            if (v < 0) 2 + skipNext() else 2
        }
        in 0xF0..0xF7 -> { // SUBC rpe1, XA
            val rpe = sub and 0x7
            val v = getRp(rpe) - getRp(RPE_XA) - cy
            setRp(rpe, v and 0xFF)
            cy = if (v < 0) 1 else 0
            2
        }
        in 0xF8..0xFF -> { // SUBC XA, rpe
            val v = getRp(RPE_XA) - getRp(sub and 0x7) - cy
            setRp(RPE_XA, v and 0xFF)
            cy = if (v < 0) 1 else 0
            2
        }
        else -> 0
    }

    private fun executeAB(opcode: Int): Int {
        return if (((opcode ushr 14) and 0x1) == 0) { // BR addr
            pc = opcode and 0x3FFF and romGetMask
            1
        } else { // CALL addr
            stackPush((pc ushr 4) and 0xF)
            stackPush(pc and 0xF)
            stackPush((mbe shl 3) or (rbe shl 2) or ((pc ushr 12) and 0x3))
            stackPush((pc ushr 8) and 0xF)
            pc = opcode and 0x3FFF and romGetMask
            3
        }
    }

    private fun readBitTarget(opcode: Int): Int = when ((opcode ushr 6) and 0x3) {
        0 -> (getHmem(opcode) ushr ((opcode ushr 4) and 0x3)) and 0x1
        1 -> (getPmeml(opcode) ushr (getReg(REG_L) and 0x3)) and 0x1
        else -> (getFmem(opcode) ushr ((opcode ushr 4) and 0x3)) and 0x1
    }

    private fun executeAC(opcode: Int): Int { // AND1 CY, bit
        cy = cy and readBitTarget(opcode)
        return 2
    }

    private fun executeAE(opcode: Int): Int { // OR1 CY, bit
        cy = cy or readBitTarget(opcode)
        return 2
    }

    private fun executeBC(opcode: Int): Int { // XOR1 CY, bit
        cy = cy xor readBitTarget(opcode)
        return 2
    }

    private fun executeBD(opcode: Int): Int { // MOV1 CY, bit
        cy = readBitTarget(opcode)
        return 2
    }

    private fun executeBE(opcode: Int): Int { // SKF bit
        return if (readBitTarget(opcode) == 0) 2 + skipNext() else 2
    }

    private fun executeBF(opcode: Int): Int { // SKT bit
        return if (readBitTarget(opcode) != 0) 2 + skipNext() else 2
    }

    // --- Display, Audio, Clock Sync ---

    override fun getVram(): ByteArray = ram.copyOfRange(VRAM_OFFSET, VRAM_OFFSET + VRAM_SIZE)

    override fun drainAudioEvents(wallTimeSec: Double): ByteArray =
        audioQueue.drainToBatch(wallTimeSec, totalCycles)

    override fun syncClockNow(
        month: Int,
        day: Int,
        hour24: Int,
        minute: Int,
        second: Int,
        force: Boolean
    ): Pair<Boolean, String> = false to "This handheld does not have a syncable real-time clock"

    // --- Binary State Export / Import ("KTKS56") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(RAM_SIZE + 256)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(cy)
        w.putByte(sp)
        w.putByte(mbe); w.putByte(mbs); w.putByte(rbe); w.putByte(rbs); w.putByte(sbs)
        w.putByte(tmod2h); w.putByte(wdtm); w.putByte(bt); w.putByte(btm)
        w.putByte(ist); w.putByte(sk); w.putByte(scc)
        w.putByte(wml); w.putByte(wmh)
        w.putByte(tm0l); w.putByte(tm0h); w.putByte(t0); w.putByte(tmod0)
        w.putByte(ime); w.putByte(ips); w.putByte(pccMode); w.putByte(pccClock)
        w.putByte(im0); w.putByte(im1); w.putByte(im2)
        w.putByte(inta); w.putByte(intc); w.putByte(inte); w.putByte(intf); w.putByte(intg); w.putByte(inth)

        w.putIntArray(portIn0)
        w.putIntArray(portIn1)
        w.putIntArray(portOutLatch)
        w.putByte(poga); w.putByte(pogb); w.putByte(pm3); w.putByte(pm6)

        w.putLong(instrCounter)
        w.putDouble(basicTimerCounter)
        w.putDouble(t0TimerCounter)
        w.putDouble(watchTimerCounter)
        w.putDouble(totalCycles)
        w.putDouble(cycleCarry)
        w.putBytes(ram)

        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nPc = r.getInt()
            val nCy = r.getByte() and 1
            val nSp = r.getByte() and 0xFF
            val nMbe = r.getByte() and 1
            val nMbs = r.getByte() and 0xF
            val nRbe = r.getByte() and 1
            val nRbs = r.getByte() and 3
            val nSbs = r.getByte() and 0xF
            val nTmod2h = r.getByte() and 0xFF
            val nWdtm = r.getByte() and 1
            val nBt = r.getByte() and 0xFF
            val nBtm = r.getByte() and 7
            val nIst = r.getByte() and 3
            val nSk = r.getByte() and 7
            val nScc = r.getByte() and 0x9
            val nWml = r.getByte() and 0xF
            val nWmh = r.getByte() and 0xB
            val nTm0l = r.getByte() and 0xC
            val nTm0h = r.getByte() and 7
            val nT0 = r.getByte() and 0xFF
            val nTmod0 = r.getByte() and 0xFF
            val nIme = r.getByte() and 1
            val nIps = r.getByte() and 7
            val nPccMode = r.getByte() and 3
            val nPccClock = r.getByte() and 3
            val nIm0 = r.getByte() and 0xF
            val nIm1 = r.getByte() and 1
            val nIm2 = r.getByte() and 3
            val nInta = r.getByte() and 0xF
            val nIntc = r.getByte() and 0xF
            val nInte = r.getByte() and 0xF
            val nIntf = r.getByte() and 0xF
            val nIntg = r.getByte() and 0xF
            val nInth = r.getByte() and 0xF

            val nPortIn0 = IntArray(PORT_COUNT)
            val nPortIn1 = IntArray(PORT_COUNT)
            val nPortOut = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPortIn0) || !r.readIntArrayInto(nPortIn1) || !r.readIntArrayInto(nPortOut)) {
                return false
            }
            val nPoga = r.getByte() and 0xFF
            val nPogb = r.getByte() and 0xFF
            val nPm3 = r.getByte() and 0xF
            val nPm6 = r.getByte() and 0xF

            val nInstr = r.getLong()
            val nBtCnt = r.getDouble()
            val nT0Cnt = r.getDouble()
            val nWtCnt = r.getDouble()
            val nTotal = r.getDouble()
            val nCarry = r.getDouble()
            val nRam = ByteArray(RAM_SIZE)
            if (!r.readBytesInto(nRam)) return false

            pc = nPc
            cy = nCy; sp = nSp
            mbe = nMbe; mbs = nMbs; rbe = nRbe; rbs = nRbs; sbs = nSbs
            tmod2h = nTmod2h; wdtm = nWdtm; bt = nBt; btm = nBtm
            ist = nIst; sk = nSk; scc = nScc
            wml = nWml; wmh = nWmh
            tm0l = nTm0l; tm0h = nTm0h; t0 = nT0; tmod0 = nTmod0
            ime = nIme; ips = nIps; pccMode = nPccMode; pccClock = nPccClock
            im0 = nIm0; im1 = nIm1; im2 = nIm2
            inta = nInta; intc = nIntc; inte = nInte; intf = nIntf; intg = nIntg; inth = nInth

            System.arraycopy(nPortIn0, 0, portIn0, 0, PORT_COUNT)
            System.arraycopy(nPortIn1, 0, portIn1, 0, PORT_COUNT)
            System.arraycopy(nPortOut, 0, portOutLatch, 0, PORT_COUNT)
            poga = nPoga; pogb = nPogb; pm3 = nPm3; pm6 = nPm6

            instrCounter = nInstr
            basicTimerCounter = nBtCnt
            t0TimerCounter = nT0Cnt
            watchTimerCounter = nWtCnt
            totalCycles = nTotal
            cycleCarry = nCarry
            System.arraycopy(nRam, 0, ram, 0, RAM_SIZE)

            updateCpuClockDiv()
            matrixInput.clearPressed()
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTKS56"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val RAM_SIZE = 0x1000
        private const val VRAM_OFFSET = 0x100
        private const val VRAM_SIZE = 256
        private const val SOUND_CHANNEL = 0

        private val BASIC_TIMER_DIV = intArrayOf(1 shl 12, 1 shl 12, 1 shl 9, 1 shl 9, 1 shl 7, 1 shl 7, 1 shl 5, 1 shl 5)
        private val WATCH_TIMER_DIV = intArrayOf(1 shl 14, 1 shl 7)
        private val TIMER_T0_DIV = intArrayOf(0, 0, 0, 0, 1 shl 10, 1 shl 8, 1 shl 6, 1 shl 4)
        private val MAIN_CLOCK_DIV = intArrayOf(64, 16, 8, 4)
        private const val WATCH_TIMER_MAIN_CLOCK_DIV = 128

        private const val PCC_MODE_NORMAL = 0
        private const val PCC_MODE_HALT = 1
        private const val PCC_MODE_STOP = 2

        private const val RPE_XA = 0
        private const val RPE_HL = 2
        private const val RPE_DE = 4
        private const val RPE_BC = 6

        private const val REG_A = 0
        private const val REG_X = 1
        private const val REG_L = 2
        private const val REG_H = 3
        private const val REG_E = 4
        private const val REG_D = 5
        private const val REG_C = 6
        private const val REG_B = 7

        private const val VRQ_INTBT = 1
        private const val VRQ_INT4 = 1
        private const val VRQ_INT0 = 2
        private const val VRQ_INT1 = 3
        private const val VRQ_INTT0 = 5

        private const val IOM_INTA_IRQBT = 0x1
        private const val IOM_INTA_IEBT = 0x2
        private const val IOM_INTA_IRQ4 = 0x4
        private const val IOM_INTA_IE4 = 0x8
        private const val IOM_INTC_IRQW = 0x1
        private const val IOM_INTC_IEW = 0x2
        private const val IOM_INTE_IRQT0 = 0x1
        private const val IOM_INTE_IET0 = 0x2
        private const val IOM_INTG_IRQ0 = 0x1
        private const val IOM_INTG_IE0 = 0x2
        private const val IOM_INTG_IRQ1 = 0x4
        private const val IOM_INTG_IE1 = 0x8
        private const val IOM_INTH_IRQ2 = 0x1
        private const val IOM_INTH_IE2 = 0x2

        private const val IOM_TM0l_START = 0x8
        private const val PORT_MODE_INPUT = 0

        private const val M_SCC_SUB_CLOCK = 0x1
        private const val M_SCC_MAIN_CLOCK_STOP = 0x8
        private const val M_WMl_SUB_CLOCK = 0x1
        private const val M_WMl_WATCH_FAST_MODE = 0x2
        private const val M_WMl_WATCH_ENABLE = 0x4
        private const val M_TM0l_COUNT = 0x4
        private const val M_IM0_FALLING_EDGE = 0x1
        private const val M_IM0_ANY_EDGE = 0x2
        private const val M_IM0_IGNORED = 0x3
        private const val M_IM0_NOISE_ELIM_DISABLE = 0x4
        private const val M_IM2_KR2KR3 = 2
        private const val M_IM2_KR0TOKR3 = 3

        private const val PORT_0 = 0
        private const val PORT_1 = 1
        private const val PORT_2 = 2
        private const val PORT_3 = 3
        private const val PORT_5 = 4
        private const val PORT_6 = 5
        private const val PORT_8 = 6
        private const val PORT_9 = 7
        const val PORT_COUNT = 8

        private val INSTR_SIZE = IntArray(256) { b ->
            when (b) {
                in 0x40..0x47,
                in 0x50..0x5F,
                0x82, 0x84, 0x85, 0x86, 0x87, 0x89, 0x8B, 0x8D, 0x8F,
                0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x99, 0x9A, 0x9B, 0x9C, 0x9D, 0x9F,
                0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7, 0xAA, 0xAC, 0xAE,
                0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB9, 0xBC, 0xBD, 0xBE, 0xBF -> 2
                0xAB -> 3
                else -> 1
            }
        }

        fun portId(name: String): Int = when (name.uppercase(Locale.US)) {
            "PORT0" -> PORT_0
            "PORT1" -> PORT_1
            "PORT2" -> PORT_2
            "PORT3" -> PORT_3
            "PORT5" -> PORT_5
            "PORT6" -> PORT_6
            "PORT8" -> PORT_8
            "PORT9" -> PORT_9
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            @Suppress("UNUSED_PARAMETER") maskOptions: JSONObject,
            peripherals: JSONObject
        ): KS56CX2XCore {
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
            peripherals.optJSONObject("direct_connection")?.let { dc ->
                val inObj = dc.optJSONObject("input")
                val outObj = dc.optJSONObject("output")
                if (inObj != null && outObj != null) {
                    val inPort = portId(inObj.optString("port", ""))
                    val outPort = portId(outObj.optString("port", ""))
                    if (inPort >= 0 && outPort >= 0) {
                        directConnections.add(
                            DirectConnectionBinding(
                                inputPort = inPort,
                                inputMask = inObj.optInt("mask", 0),
                                outputPort = outPort,
                                outputMask = outObj.optInt("mask", 0)
                            )
                        )
                    }
                }
            }

            return KS56CX2XCore(
                rom = romBytes,
                clockHz = clockHz,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections
            )
        }
    }
}
