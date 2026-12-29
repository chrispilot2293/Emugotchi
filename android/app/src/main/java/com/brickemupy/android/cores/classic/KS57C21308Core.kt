package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject
import java.util.Locale

/**
 * 100% pure-Kotlin (ART) opcode-accurate Samsung KS57C21308 4-bit core
 * (Pocket Puppy, etc.).
 */
class KS57C21308Core internal constructor(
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

    // Memory (4-bit nibbles, or 5-bit VRAM entries 0..0x1F at PASR=0x13 / offset 0x1400)
    private val ram = ByteArray(RAM_SIZE)

    // CPU & system registers
    private var pc = 0
    private var cy = 0
    private var sp = 0

    private var emb = 0
    private var smb = 0
    private var erb = 0
    private var srb = 0
    private var bcnt = 0
    private var bmod = 0
    private var ist = 0
    private var sk = 0
    private var scmod = 0

    private var pasr = 0

    private var wmodl = 0
    private var wmodh = 0

    private var tmod0l = 0
    private var tmod0h = 0
    private var toe0 = 0
    private var lmod0 = 0
    private var lmod1 = 0
    private var tcnt0 = 0
    private var tref0 = 0xFF

    private var bsc0 = 0
    private var bsc1 = 0
    private var bsc2 = 0
    private var bsc3 = 0

    private var ime = 0
    private var ipr = 0
    private var pconMode = 0
    private var pconClock = 0
    private var im0 = 0
    private var im1 = 0
    private var im2 = 0
    private var int4b = 0
    private var intw = 0
    private var intt0 = 0
    private var intp0 = 0
    private var int01 = 0
    private var int2 = 0

    // Ports: [0] = external low mask, [1] = external high mask
    private val portIn0 = IntArray(PORT_COUNT)
    private val portIn1 = IntArray(PORT_COUNT)
    private val portOutLatch = IntArray(PORT_COUNT)
    private var port4Tc0Out = 0

    private var pumod0 = 0
    private var pmg2 = 0

    private var pm2 = 0
    private var pm4 = 0
    private var pm5 = 0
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

        emb = 0
        smb = 0
        erb = 0
        srb = 0
        bcnt = 0
        bmod = 0
        ist = 0
        sk = 0
        scmod = 0

        pasr = 0

        wmodl = 0
        wmodh = 0

        tmod0l = 0
        tmod0h = 0
        toe0 = 0
        lmod0 = 0
        lmod1 = 0
        tcnt0 = 0
        tref0 = 0xFF

        bsc0 = 0
        bsc1 = 0
        bsc2 = 0
        bsc3 = 0

        ime = 0
        ipr = 0
        pconMode = 0
        pconClock = 0
        im0 = 0
        im1 = 0
        im2 = 0
        int4b = 0
        intw = 0
        intt0 = 0
        intp0 = 0
        int01 = 0
        int2 = 0

        portIn0.fill(0)
        portIn1.fill(0)
        portOutLatch.fill(0)
        port4Tc0Out = 0

        pumod0 = 0
        pmg2 = 0

        pm2 = 0
        pm4 = 0
        pm5 = 0
        pm6 = 0

        ram.fill(0)
        updateCpuClockDiv()
    }

    private fun internalReset() {
        soundToggle(0, 0)
        initRegisters()
        goVector(0)
    }

    override fun reset() {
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
        cpuClockDiv = if ((scmod and IO_SCMOD_SELECT_FXT) != 0) {
            subClockDiv * 4.0
        } else {
            MAIN_CLOCK_DIV[pconClock and 0x3].toDouble()
        }
    }

    // --- Port helpers ---

    private fun getIoPort0(): Int =
        (portIn0[PORT_0].inv() and (portIn1[PORT_0] or (if ((lmod1 and IO_LMOD1_P0PULLUP) != 0) 15 else 0))) and 0xF

    private fun getIoPort1(): Int =
        (portIn0[PORT_1].inv() and (portIn1[PORT_1] or (if ((pumod0 and IO_PUMOD0_PUR1) != 0) 15 else 0))) and 0xF

    private fun getIoPort2(): Int {
        val ext = (portIn0[PORT_2].inv() and (portIn1[PORT_2] or (if ((pumod0 and IO_PUMOD0_PUR2) != 0) 15 else 0))) and 0xF
        return ((ext and pm2.inv()) or (portOutLatch[PORT_2] and pm2)) and 0xF
    }

    private fun getIoPort4(): Int {
        val ext = (portIn0[PORT_4].inv() and (portIn1[PORT_4] or (if ((pumod0 and IO_PUMOD0_PUR4) != 0) 15 else 0))) and 0xF
        return ((ext and pm4.inv()) or ((portOutLatch[PORT_4] or port4Tc0Out) and pm4)) and 0xF
    }

    private fun getIoPort5(): Int {
        val ext = (portIn0[PORT_5].inv() and (portIn1[PORT_5] or (if ((pumod0 and IO_PUMOD0_PUR5) != 0) 15 else 0))) and 0xF
        return ((ext and pm5.inv()) or (portOutLatch[PORT_5] and pm5)) and 0xF
    }

    private fun getIoPort6(): Int {
        val ext = (portIn0[PORT_6].inv() and (portIn1[PORT_6] or (if ((pumod0 and IO_PUMOD0_PUR6) != 0) 15 else 0))) and 0xF
        return ((ext and pm6.inv()) or (portOutLatch[PORT_6] and pm6)) and 0xF
    }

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
        0xF86 -> bcnt and 0xF
        0xF87 -> (bcnt ushr 4) and 0xF
        0xF92 -> toe0
        0xF94 -> tcnt0 and 0xF
        0xF95 -> (tcnt0 ushr 4) and 0xF
        0xFB0 -> (ist shl 2) or (emb shl 1) or erb
        0xFB3 -> (pconMode shl 2) or pconClock
        0xFB4 -> im0
        0xFB5 -> im1
        0xFB6 -> im2
        0xFB8 -> int4b
        0xFBA -> intw
        0xFBC -> intt0
        0xFBD -> intp0
        0xFBE -> int01
        0xFBF -> int2
        0xFC0 -> bsc0
        0xFC1 -> bsc1
        0xFC2 -> bsc2
        0xFC3 -> bsc3
        0xFF0 -> getIoPort0()
        0xFF1 -> getIoPort1()
        0xFF2 -> getIoPort2()
        0xFF4 -> getIoPort4()
        0xFF5 -> getIoPort5()
        0xFF6 -> getIoPort6()
        else -> 0
    }

    private fun writeIo(addr: Int, rawValue: Int) {
        val value = rawValue and 0xF
        when (addr) {
            0xF80 -> sp = (sp and 0xF0) or (value and 0xE)
            0xF81 -> sp = (sp and 0x0F) or (value shl 4)
            0xF85 -> {
                bmod = value and 0x7
                if ((value and 0x8) != 0) {
                    int4b = int4b and IO_INT4B_IRQBT.inv()
                    bcnt = 0
                }
            }
            0xF88 -> wmodl = value
            0xF89 -> {
                if ((value and IO_WMODl_WATCH_ENABLE) != 0) {
                    intw = intw or IO_INTW_IRQW
                    if ((wmodh and IO_WMODl_WATCH_ENABLE) == 0) {
                        watchTimerCounter = 0.0
                    }
                }
                wmodh = value and 0xB
            }
            0xF8C -> lmod0 = value
            0xF8D -> lmod1 = value
            0xF90 -> {
                if ((value and IO_TMOD0l_CLEAR) != 0) {
                    intt0 = intt0 and IO_INTT0_IRQT0.inv()
                    tcnt0 = 0
                }
                tmod0l = value and (IO_TMOD0l_ENABLE or IO_TMOD0l_CLEAR)
            }
            0xF91 -> tmod0h = value and IO_TMOD0h_CP
            0xF92 -> toe0 = value and IO_TOE0_TOE0
            0xF96 -> tref0 = (tref0 and 0xF0) or value
            0xF97 -> tref0 = (tref0 and 0x0F) or (value shl 4)
            0xFA0 -> pasr = (pasr and 0xF0) or value
            0xFA1 -> pasr = ((value and 0x1) shl 4) or (pasr and 0x0F)
            0xFB0 -> {
                ist = (value ushr 2) and 0x3
                emb = (value ushr 1) and 0x1
                erb = value and 0x1
            }
            0xFB1 -> {
                cy = (value ushr 3) and 0x1
                sk = value and 0x7
            }
            0xFB2 -> {
                ime = (value ushr 3) and 0x1
                ipr = value and 0x7
            }
            0xFB3 -> {
                pconMode = (value ushr 2) and 0x3
                pconClock = value and 0x3
                updateCpuClockDiv()
            }
            0xFB4 -> im0 = value
            0xFB5 -> im1 = value and 0x1
            0xFB6 -> im2 = value and 0x3
            0xFB7 -> {
                scmod = value and 0x9
                updateCpuClockDiv()
            }
            0xFB8 -> int4b = value
            0xFBA -> intw = value
            0xFBC -> intt0 = value
            0xFBD -> intp0 = value
            0xFBE -> int01 = value
            0xFBF -> int2 = value
            0xFC0 -> bsc0 = value
            0xFC1 -> bsc1 = value
            0xFC2 -> bsc2 = value
            0xFC3 -> bsc3 = value
            0xFDC -> pumod0 = (pumod0 and 0xF0) or value
            0xFDD -> pumod0 = (pumod0 and 0x0F) or (value shl 4)
            0xFE8 -> pm2 = (value and IO_PMG1L_PM2) ushr 2
            0xFE9 -> pm6 = value
            0xFEA -> {
                pmg2 = value
                if ((value and IO_PMG2_PM4) != 0) pm4 = 0xF
                if ((value and IO_PMG2_PM5) != 0) pm5 = 0xF
            }
            0xFF2 -> {
                portOutLatch[PORT_2] = value
                notifyPortOutput(PORT_2, value)
            }
            0xFF4 -> {
                portOutLatch[PORT_4] = value
                notifyPortOutput(PORT_4, value)
            }
            0xFF5 -> {
                portOutLatch[PORT_5] = value
                notifyPortOutput(PORT_5, value)
            }
            0xFF6 -> {
                portOutLatch[PORT_6] = value
                notifyPortOutput(PORT_6, value)
            }
        }
    }

    // --- Input / Pin handling ---

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        if (port !in 0 until PORT_COUNT) return
        val m = mask and 0xF
        val lvlIdx = if (level > 0) 1 else 0
        when (port) {
            PORT_0 -> {
                val prevPort = getIoPort0()
                portIn0[PORT_0] = portIn0[PORT_0] and m.inv()
                portIn1[PORT_0] = portIn1[PORT_0] and m.inv()
                if (level >= 0) {
                    if (lvlIdx == 0) portIn0[PORT_0] = portIn0[PORT_0] or m
                    else portIn1[PORT_0] = portIn1[PORT_0] or m
                }
                if (prevPort != getIoPort0() && level == 0) {
                    intp0 = intp0 or IO_INTP0_IRQP0
                }
            }
            PORT_1 -> {
                val prevPort = getIoPort1()
                portIn0[PORT_1] = portIn0[PORT_1] and m.inv()
                portIn1[PORT_1] = portIn1[PORT_1] and m.inv()
                if (level >= 0) {
                    if (lvlIdx == 0) portIn0[PORT_1] = portIn0[PORT_1] or m
                    else portIn1[PORT_1] = portIn1[PORT_1] or m
                }
                if (prevPort != getIoPort1()) {
                    if ((m and 0x2) != 0 && im1 != IO_IM1_IGNORED &&
                        (((im1 and IO_IM1_FALLING_EDGE) != level) || ((im1 and IO_IM1_ANY_EDGE) != 0))
                    ) {
                        int01 = int01 or IO_INT01_IRQ1
                    }
                    if ((m and 0x1) != 0 && im0 != IO_IM0_IGNORED &&
                        (((im0 and IO_IM0_FALLING_EDGE) != level) || ((im0 and IO_IM0_ANY_EDGE) != 0))
                    ) {
                        int01 = int01 or IO_INT01_IRQ0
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
                    (im2 == IO_IM2_KR0TOKR3 || (im2 == IO_IM2_KR2KR3 && (m and 0xC) != 0))
                ) {
                    int2 = int2 or IO_INT2_IRQ2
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

    private fun processTimers(execCycles: Double) {
        if ((scmod and IO_SCMOD_DISABLE_FX) == 0) {
            basicTimerCounter -= execCycles
            while (basicTimerCounter <= 0.0) {
                basicTimerCounter += BASIC_TIMER_DIV[bmod and 0x7].toDouble()
                bcnt = (bcnt + 1) and 0xFF
                if (bcnt == 0) {
                    int4b = int4b or IO_INT4B_IRQBT
                }
            }

            if (tmod0h >= 4 && (tmod0l and IO_TMOD0l_ENABLE) != 0) {
                t0TimerCounter -= execCycles
                val div = TIMER_T0_DIV[tmod0h and 0x7].toDouble()
                while (t0TimerCounter <= 0.0) {
                    t0TimerCounter += div
                    tcnt0 += 1
                    if (tcnt0 > tref0) {
                        intt0 = intt0 or IO_INTT0_IRQT0
                        tcnt0 = 0
                        port4Tc0Out = (if (toe0 > 0) 0xF else 0) and (port4Tc0Out xor PORT4_TC0_OUT_PIN)
                        soundToggle(port4Tc0Out, 0)
                    }
                }
            }
        }

        if ((wmodl and IO_WMODl_WATCH_ENABLE) != 0) {
            watchTimerCounter -= execCycles
            val fastIdx = if ((wmodl and IO_WMODl_WATCH_FAST_MODE) != 0) 1 else 0
            val step = if ((wmodl and IO_WMODl_SUB_CLOCK) != 0) {
                WATCH_TIMER_DIV[fastIdx].toDouble() * subClockDiv
            } else {
                (WATCH_TIMER_DIV[fastIdx] * WATCH_TIMER_MAIN_CLOCK_DIV).toDouble()
            }
            while (watchTimerCounter <= 0.0) {
                watchTimerCounter += step
                intw = intw or IO_INTW_IRQW
            }
        }
    }

    private fun goVector(addr: Int) {
        val vector = readRomWord(addr)
        emb = (vector ushr 15) and 0x1
        erb = (vector ushr 14) and 0x1
        pc = vector and romGetMask
    }

    private fun interrupt(irqN: Int) {
        val vectorAddr = irqN shl 1
        stackPush((cy shl 3) or sk)
        stackPush((ist shl 2) or (emb shl 1) or erb)
        stackPush((pc ushr 4) and 0xF)
        stackPush(pc and 0xF)
        stackPush((emb shl 3) or (erb shl 2) or ((pc ushr 12) and 0x1))
        stackPush((pc ushr 8) and 0xF)
        goVector(vectorAddr)
        ist = (ist + 1) and 0x3
        when (irqN) {
            VRQ_INT4B -> {
                if ((int4b and IO_INT4B_IEBT) == 0) {
                    int4b = int4b and IO_INT4B_IRQ4.inv()
                } else if ((int4b and IO_INT4B_IE4) == 0) {
                    int4b = int4b and IO_INT4B_IRQBT.inv()
                }
            }
            VRQ_INTT0 -> intt0 = intt0 and IO_INTT0_IRQT0.inv()
            VRQ_INTP0 -> intp0 = intp0 and IO_INTP0_IRQP0.inv()
            VRQ_INT0 -> int01 = int01 and IO_INT01_IRQ0.inv()
            VRQ_INT1 -> int01 = int01 and IO_INT01_IRQ1.inv()
        }
    }

    private fun getInterruptVector(): Int {
        var irqN = 0
        if ((intt0 and IO_INTT0_IET0) != 0 && (intt0 and IO_INTT0_IRQT0) != 0) {
            if (VRQ_INTT0 == ipr && ist <= 1) return VRQ_INTT0
            else if (ist == 0) irqN = VRQ_INTT0
        }
        if ((intp0 and IO_INTP0_IEP0) != 0 && (intp0 and IO_INTP0_IRQP0) != 0) {
            if (VRQ_INTP0 == ipr && ist <= 1) return VRQ_INTP0
            else if (ist == 0) irqN = VRQ_INTP0
        }
        if ((int01 and IO_INT01_IE1) != 0 && (int01 and IO_INT01_IRQ1) != 0) {
            if (VRQ_INT1 == ipr && ist <= 1) return VRQ_INT1
            else if (ist == 0) irqN = VRQ_INT1
        }
        if ((int01 and IO_INT01_IE0) != 0 && (int01 and IO_INT01_IRQ0) != 0) {
            if (VRQ_INT0 == ipr && ist <= 1) return VRQ_INT0
            else if (ist == 0) irqN = VRQ_INT0
        }
        if ((int4b and IO_INT4B_IE4) != 0 && (int4b and IO_INT4B_IRQ4) != 0) {
            if (VRQ_INT4 == ipr && ist <= 1) return VRQ_INT4
            else if (ist == 0) irqN = VRQ_INT4
        }
        if ((int4b and IO_INT4B_IEBT) != 0 && (int4b and IO_INT4B_IRQBT) != 0) {
            if (VRQ_INT4B == ipr && ist <= 1) return VRQ_INT4B
            else if (ist == 0) irqN = VRQ_INT4B
        }
        return irqN
    }

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry
        while (remaining > 0.0) {
            var execCycles = cpuClockDiv
            if (pconMode == PCC_MODE_NORMAL) {
                val b = readRomByte(pc)
                val size = INSTR_SIZE[b]
                val opcode = if (size == 1) b else readRomBytes(pc, size)
                pc += size
                val mult = executeMain(b, opcode)
                execCycles *= mult.toDouble()
                instrCounter++
            } else if (
                ((intw and IO_INTW_IRQW) != 0 && (intw and IO_INTW_IEW) != 0) ||
                ((int2 and IO_INT2_IRQ2) != 0 && (int2 and IO_INT2_IE2) != 0) ||
                ((int01 and IO_INT01_IRQ0) != 0 && (int01 and IO_INT01_IE0) != 0 && (im0 and IO_IM0_NOISE_ELIM_DISABLE) != 0) ||
                ((int01 and IO_INT01_IRQ1) != 0 && (int01 and IO_INT01_IE1) != 0) ||
                ((intt0 and IO_INTT0_IRQT0) != 0 && (intt0 and IO_INTT0_IET0) != 0) ||
                ((int4b and IO_INT4B_IRQ4) != 0 && (int4b and IO_INT4B_IE4) != 0) ||
                ((int4b and IO_INT4B_IRQBT) != 0 && (int4b and IO_INT4B_IEBT) != 0)
            ) {
                pconMode = PCC_MODE_NORMAL
            }

            if (ime != 0) {
                val irqN = getInterruptVector()
                if (irqN > 0) {
                    interrupt(irqN)
                }
            }

            processTimers(execCycles)

            val step = if (execCycles > 0.0) execCycles else cpuClockDiv.coerceAtLeast(1.0)
            totalCycles += step
            remaining -= step
        }
        cycleCarry = -remaining
    }

    // --- Memory & Register Helpers ---

    private fun getMem(addr: Int): Int {
        val mb = if (emb != 0 || addr < 0x80) emb * smb else 15
        return when (mb) {
            0 -> ram[addr].toInt() and 0xF
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (full < RAM_SIZE) ram[full].toInt() and 0x1F else 0
            }
            else -> readIo(0xF00 + addr)
        }
    }

    private fun getMemByte(addr: Int): Int {
        val mb = if (emb != 0 || addr < 0x80) emb * smb else 15
        return when (mb) {
            0 -> {
                val a = addr and 0xFE
                ((ram[a + 1].toInt() and 0xF) shl 4) or (ram[a].toInt() and 0xF)
            }
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (pasr == 0x13) {
                    if (full < RAM_SIZE) ram[full].toInt() and 0x1F else 0
                } else {
                    if ((full or 1) < RAM_SIZE) {
                        ((ram[full or 1].toInt() and 0xF) shl 4) or (ram[full and 0xFFE].toInt() and 0xF)
                    } else 0
                }
            }
            else -> {
                val base = 0xF00 + (addr and 0xFE)
                (readIo(base + 1) shl 4) or readIo(base)
            }
        }
    }

    private fun setMem(addr: Int, value: Int) {
        val mb = if (emb != 0 || addr < 0x80) emb * smb else 15
        when (mb) {
            0 -> ram[addr] = (value and 0xF).toByte()
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (full < RAM_SIZE) ram[full] = (value and 0xF).toByte()
            }
            else -> writeIo(0xF00 + addr, value)
        }
    }

    private fun setMemByte(addr: Int, value: Int) {
        val mb = if (emb != 0 || addr < 0x80) emb * smb else 15
        when (mb) {
            0 -> {
                val a = addr and 0xFE
                ram[a] = (value and 0xF).toByte()
                ram[a + 1] = ((value ushr 4) and 0xF).toByte()
            }
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (pasr == 0x13) {
                    if (full < RAM_SIZE) ram[full] = (value and 0x1F).toByte()
                } else {
                    if ((full or 1) < RAM_SIZE) {
                        ram[full and 0xFFE] = (value and 0xF).toByte()
                        ram[full or 1] = ((value ushr 4) and 0xF).toByte()
                    }
                }
            }
            else -> {
                val base = 0xF00 + (addr and 0xFE)
                writeIo(base, value and 0xF)
                writeIo(base + 1, (value ushr 4) and 0xF)
            }
        }
    }

    private fun getAhl(): Int {
        val mb = emb * smb
        val hl = getRp(RP_HL)
        return when (mb) {
            0 -> ram[hl].toInt() and 0xF
            1 -> {
                val full = ((pasr + 1) shl 8) + hl
                if (full < RAM_SIZE) ram[full].toInt() and 0x1F else 0
            }
            else -> readIo(0xF00 + hl)
        }
    }

    private fun setAhl(value: Int) {
        val mb = emb * smb
        val hl = getRp(RP_HL)
        when (mb) {
            0 -> ram[hl] = (value and 0xF).toByte()
            1 -> {
                val full = ((pasr + 1) shl 8) + hl
                if (full < RAM_SIZE) ram[full] = (value and 0xF).toByte()
            }
            else -> writeIo(0xF00 + hl, value)
        }
    }

    private fun getAhlByte(): Int {
        val mb = emb * smb
        val hl = getRp(RP_HL)
        return when (mb) {
            0 -> {
                val a = hl and 0xFE
                ((ram[a + 1].toInt() and 0xF) shl 4) or (ram[a].toInt() and 0xF)
            }
            1 -> {
                val full = ((pasr + 1) shl 8) + hl
                if (pasr == 0x13) {
                    if (full < RAM_SIZE) ram[full].toInt() and 0x1F else 0
                } else {
                    if ((full or 1) < RAM_SIZE) {
                        ((ram[full or 1].toInt() and 0xF) shl 4) or (ram[full and 0xFFE].toInt() and 0xF)
                    } else 0
                }
            }
            else -> {
                val base = 0xF00 + (hl and 0xFE)
                (readIo(base + 1) shl 4) or readIo(base)
            }
        }
    }

    private fun setAhlByte(value: Int) {
        val mb = emb * smb
        val hl = getRp(RP_HL)
        when (mb) {
            0 -> {
                val a = hl and 0xFE
                ram[a] = (value and 0xF).toByte()
                ram[a + 1] = ((value ushr 4) and 0xF).toByte()
            }
            1 -> {
                val full = ((pasr + 1) shl 8) + hl
                if (pasr == 0x13) {
                    if (full < RAM_SIZE) ram[full] = (value and 0x1F).toByte()
                } else {
                    if ((full or 1) < RAM_SIZE) {
                        ram[full and 0xFFE] = (value and 0xF).toByte()
                        ram[full or 1] = ((value ushr 4) and 0xF).toByte()
                    }
                }
            }
            else -> {
                val base = 0xF00 + (hl and 0xFE)
                writeIo(base, value and 0xF)
                writeIo(base + 1, (value ushr 4) and 0xF)
            }
        }
    }

    private fun getHmem(opcode: Int): Int {
        val addr = (getReg(REG_H) shl 4) or (opcode and 0xF)
        val mb = emb * smb
        return when (mb) {
            0 -> ram[addr].toInt() and 0xF
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (full < RAM_SIZE) ram[full].toInt() and 0x1F else 0
            }
            else -> readIo(0xF00 + addr)
        }
    }

    private fun setHmem(opcode: Int, value: Int) {
        val addr = (getReg(REG_H) shl 4) or (opcode and 0xF)
        val mb = emb * smb
        when (mb) {
            0 -> ram[addr] = (value and 0xF).toByte()
            1 -> {
                val full = ((pasr + 1) shl 8) + addr
                if (full < RAM_SIZE) ram[full] = (value and 0xF).toByte()
            }
            else -> writeIo(0xF00 + addr, value)
        }
    }

    private fun getMembAl(opcode: Int): Int {
        val addr = (0xFC0 + ((opcode and 0xF) shl 2)) or (getReg(REG_L) ushr 2)
        return readIo(addr)
    }

    private fun setMembAl(opcode: Int, value: Int) {
        val addr = (0xFC0 + ((opcode and 0xF) shl 2)) or (getReg(REG_L) ushr 2)
        writeIo(addr, value)
    }

    private fun getMema(opcode: Int): Int = readIo(0xFB0 + (opcode and 0b01001111))

    private fun setMema(opcode: Int, value: Int) = writeIo(0xFB0 + (opcode and 0b01001111), value)

    private fun getReg(reg: Int): Int = ram[erb * srb * 8 + reg].toInt() and 0xF

    private fun setReg(reg: Int, value: Int) {
        ram[erb * srb * 8 + reg] = (value and 0xF).toByte()
    }

    private fun getRp(rp: Int): Int {
        val offset = erb * srb * 8 + (rp and 0x6)
        return ((ram[offset + 1].toInt() and 0xF) shl 4) or (ram[offset].toInt() and 0xF)
    }

    private fun setRp(rp: Int, value: Int) {
        val offset = erb * srb * 8 + (rp and 0x6)
        ram[offset] = (value and 0xF).toByte()
        ram[offset + 1] = ((value ushr 4) and 0xF).toByte()
    }

    private fun stackPush(value: Int) {
        sp = (sp - 1) and 0xFF
        ram[sp] = (value and 0xF).toByte()
    }

    private fun stackPushByte(value: Int) {
        sp = (sp - 1) and 0xFF
        ram[sp] = ((value ushr 4) and 0xF).toByte()
        sp = (sp - 1) and 0xFF
        ram[sp] = (value and 0xF).toByte()
    }

    private fun stackPop(): Int {
        val s = sp
        sp = (s + 1) and 0xFF
        return ram[s].toInt() and 0xF
    }

    private fun stackPopByte(): Int {
        val spl = sp
        val sph = (sp + 1) and 0xFF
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
        in 0x00..0x0F -> { // JR -raddr
            pc -= (16 - (opcode and 0xF))
            2
        }
        in 0x10..0x1F -> { // JR +raddr
            pc += (opcode and 0xF)
            2
        }
        in 0x20..0x27, in 0x30..0x37, in 0x40..0x47, in 0x50..0x57, in 0x60..0x67, in 0x70..0x77 -> { // REF
            val taddr = (opcode and 0xF0) or ((opcode shl 1) and 0x0E)
            val b0 = readRomByte(taddr)
            when (b0 and 0xC0) {
                0x00 -> {
                    pc = readRomWord(taddr) and romGetMask
                    3
                }
                0x40 -> {
                    stackPush(0)
                    stackPush((emb shl 1) or erb)
                    stackPush((pc ushr 4) and 0xF)
                    stackPush(pc and 0xF)
                    stackPush((pc ushr 12) and 0x3)
                    stackPush((pc ushr 8) and 0xF)
                    pc = readRomWord(taddr) and romGetMask
                    3
                }
                else -> {
                    val bytesCount = INSTR_SIZE[b0]
                    if (bytesCount == 1) {
                        val t1 = executeMain(b0, b0)
                        val b1 = readRomByte(taddr + 1)
                        1 + t1 + executeMain(b1, b1)
                    } else {
                        val op = readRomBytes(taddr, bytesCount)
                        1 + executeMain(b0, op)
                    }
                }
            }
        }
        0x28, 0x2A, 0x2C, 0x2E -> { setRp(opcode and 0x6, stackPopByte()); 1 }
        0x29, 0x2B, 0x2D, 0x2F -> { stackPushByte(getRp(opcode and 0x6)); 1 }
        0x38 -> if (getReg(REG_A) == getAhl()) 1 + skipNext() else 1 // CPSE A, @HL
        0x39 -> { setReg(REG_A, getReg(REG_A) and getAhl()); 1 } // AND A, @HL
        0x3A -> { setReg(REG_A, getReg(REG_A) or getAhl()); 1 } // OR A, @HL
        0x3B -> { setReg(REG_A, getReg(REG_A) xor getAhl()); 1 } // XOR A, @HL
        0x3C -> { // SBC A, @HL
            val newA = getReg(REG_A) - getAhl() - cy
            setReg(REG_A, newA and 0xF)
            cy = if (newA < 0) 1 else 0
            val next = readRomByte(pc)
            if ((next ushr 4) == 0b1010) {
                if (cy != 0) {
                    pc += 1
                    setReg(REG_A, (getReg(REG_A) + (next and 0xF)) and 0xF)
                    2
                } else 1 + skipNext()
            } else 1
        }
        0x3D -> { // SBS A, @HL
            val newA = getReg(REG_A) - getAhl()
            setReg(REG_A, newA and 0xF)
            if (newA < 0) 1 + skipNext() else 1
        }
        0x3E -> { // ADC A, @HL
            val newA = getReg(REG_A) + getAhl() + cy
            setReg(REG_A, newA and 0xF)
            cy = if (newA > 15) 1 else 0
            val next = readRomByte(pc)
            if ((next ushr 4) == 0b1010) {
                if (cy != 0) {
                    1 + skipNext()
                } else {
                    pc += 1
                    setReg(REG_A, (getReg(REG_A) + (next and 0xF)) and 0xF)
                    2
                }
            } else 1
        }
        0x3F -> { // ADS A, @HL
            val newA = getReg(REG_A) + getAhl()
            setReg(REG_A, newA and 0xF)
            if (newA > 15) 1 + skipNext() else 1
        }
        in 0x48..0x4F -> { // DECS r
            val reg = opcode and 0x7
            val v = (getReg(reg) - 1) and 0xF
            setReg(reg, v)
            if (v == 0xF) 1 + skipNext() else 1
        }
        in 0x58..0x5F -> { // INCS r
            val reg = opcode and 0x7
            val v = (getReg(reg) + 1) and 0xF
            setReg(reg, v)
            if (v == 0) 1 + skipNext() else 1
        }
        in 0x68..0x6F -> { // XCH A, ra
            val reg = opcode and 0x7
            val bufA = getReg(REG_A)
            setReg(REG_A, getReg(reg))
            setReg(reg, bufA)
            1
        }
        0x79 -> { // XCH A, da
            val a = opcode and 0xFF
            val bufA = getReg(REG_A)
            setReg(REG_A, getMem(a))
            setMem(a, bufA)
            2
        }
        0x7A -> { // XCH A, @HL+
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            val newL = (getReg(REG_L) + 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0) 2 + skipNext() else 1
        }
        0x7B -> { // XCH A, @HL-
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            val newL = (getReg(REG_L) - 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0xF) 2 + skipNext() else 1
        }
        0x7D -> { // XCH A, @HL
            val bufA = getReg(REG_A)
            setReg(REG_A, getAhl())
            setAhl(bufA)
            1
        }
        0x7E -> { // XCH A, @WX
            val wx = getRp(RP_WX)
            val bufA = getReg(REG_A)
            setReg(REG_A, ram[wx].toInt() and 0xF)
            ram[wx] = (bufA and 0xF).toByte()
            1
        }
        0x7F -> { // XCH A, @WL
            val wl = (getReg(REG_W) shl 4) or getReg(REG_L)
            val bufA = getReg(REG_A)
            setReg(REG_A, ram[wl].toInt() and 0xF)
            ram[wl] = (bufA and 0xF).toByte()
            1
        }
        0x81 -> { // LD EA, #imm (string effect)
            setRp(RP_EA, opcode and 0xFF)
            var cycleCount = 2
            var next = readRomByte(pc)
            while ((next ushr 4) == 0b1011 || next == 0b10000001) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0x82, 0x84, 0x86 -> { // INCS rrb
            val newRp = (getRp(opcode and 0x6) + 1) and 0xFF
            setRp(opcode and 0x6, newRp)
            if (newRp == 0) 1 + skipNext() else 1
        }
        0x83 -> { // LD HL, #imm (string effect)
            setRp(RP_HL, opcode and 0xFF)
            var cycleCount = 2
            var next = readRomByte(pc)
            while (next == 0b10000011) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0x85 -> { setRp(RP_WX, opcode and 0xFF); 2 }
        0x87 -> { setRp(RP_YZ, opcode and 0xFF); 2 }
        0x88 -> { // RRC A
            val a = getReg(REG_A)
            val newCy = a and 0x1
            setReg(REG_A, (a ushr 1) or (cy shl 3))
            cy = newCy
            1
        }
        0x89 -> { setMem(opcode and 0xFF, getReg(REG_A)); 2 } // LD da, A
        0x8A -> { // LDI A, @HL
            setReg(REG_A, getAhl())
            val newL = (getReg(REG_L) + 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0) 2 + skipNext() else 1
        }
        0x8B -> { // LDD A, @HL
            setReg(REG_A, getAhl())
            val newL = (getReg(REG_L) - 1) and 0xF
            setReg(REG_L, newL)
            if (newL == 0xF) 2 + skipNext() else 1
        }
        0x8C -> { setReg(REG_A, getMem(opcode and 0xFF)); 2 } // LD A, da
        0x8D -> { setReg(REG_A, getAhl()); 1 } // LD A, @HL
        0x8E -> { setReg(REG_A, ram[getRp(RP_WX)].toInt() and 0xF); 1 } // LD A, @WX
        0x8F -> { setReg(REG_A, ram[(getReg(REG_W) shl 4) or getReg(REG_L)].toInt() and 0xF); 1 } // LD A, @WL
        in 0x90..0x9F -> { // JPS addr12
            pc = ((pc and 0xF000) or (opcode and 0xFFF)) and romGetMask
            2
        }
        in 0xA0..0xAF -> { // ADS A, #im
            val newA = getReg(REG_A) + (opcode and 0xF)
            setReg(REG_A, newA and 0xF)
            if (newA > 15) 1 + skipNext() else 1
        }
        in 0xB0..0xBF -> { // LD A, #im (string effect)
            setReg(REG_A, opcode and 0xF)
            var cycleCount = 1
            var next = readRomByte(pc)
            while ((next ushr 4) == 0b1011 || next == 0b10000001) {
                cycleCount++
                pc += INSTR_SIZE[next]
                next = readRomByte(pc)
            }
            cycleCount
        }
        0xC0, 0xD0, 0xE0, 0xF0 -> { // BITR da.bit
            val a = opcode and 0xFF
            setMem(a, getMem(a) and (1 shl ((opcode ushr 12) and 0x3)).inv())
            2
        }
        0xC1, 0xD1, 0xE1, 0xF1 -> { // BITS da.bit
            val d = opcode and 0xFF
            setMem(d, getMem(d) or (1 shl ((opcode ushr 12) and 0x3)))
            2
        }
        0xC2, 0xD2, 0xE2, 0xF2 -> { // BTSF da.bit
            if ((getMem(opcode and 0xFF) and (1 shl ((opcode ushr 12) and 0x3))) == 0) 2 + skipNext() else 2
        }
        0xC3, 0xD3, 0xE3, 0xF3 -> { // BTST da.bit
            if ((getMem(opcode and 0xFF) and (1 shl ((opcode ushr 12) and 0x3))) != 0) 2 + skipNext() else 2
        }
        0xC4 -> { setAhl(getReg(REG_A)); 1 } // LD @HL, A
        0xC5 -> { // RET
            pc = stackPop() shl 8
            pc = pc or ((stackPop() shl 12) and 0x1000)
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            val sv = stackPop()
            emb = (sv ushr 1) and 0x1
            erb = sv and 0x1
            stackPop()
            pc = pc and romGetMask
            3
        }
        0xC8 -> { // LDC EA, @EA
            setRp(RP_EA, readRomByte((pc and 0xFF00) or getRp(RP_EA)))
            3
        }
        0xC9 -> { // ADS EA, #imm
            val v = getRp(RP_EA) + (opcode and 0xFF)
            setRp(RP_EA, v and 0xFF)
            if (v > 255) 2 + skipNext() else 2
        }
        0xCA -> { // INCS da
            val d = opcode and 0xFF
            val v = (getMem(d) + 1) and 0xF
            setMem(d, v)
            if (v == 0) 2 + skipNext() else 2
        }
        0xCC -> { // LDC EA, @WX
            setRp(RP_EA, readRomByte((pc and 0xFF00) or getRp(RP_WX)))
            3
        }
        0xCD -> { setMemByte(opcode and 0xFF, getRp(RP_EA)); 2 } // LD da, EA
        0xCE -> { setRp(RP_EA, getMemByte(opcode and 0xFE)); 2 } // LD EA, da
        0xCF -> { // XCH EA, da
            val d = opcode and 0xFF
            val bufEa = getRp(RP_EA)
            setRp(RP_EA, getMemByte(d))
            setMemByte(d, bufEa)
            2
        }
        0xD5 -> { // IRET
            pc = stackPop() shl 8
            var sv = stackPop()
            pc = pc or ((sv shl 12) and 0x1000)
            emb = (sv ushr 3) and 0x1
            erb = (sv ushr 2) and 0x1
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            sv = stackPop()
            ist = (sv ushr 2) and 0x3
            emb = (sv ushr 1) and 0x1
            erb = sv and 0x1
            sv = stackPop()
            cy = (sv ushr 3) and 0x1
            sk = sv and 0x7
            pc = pc and romGetMask
            3
        }
        0xD6 -> { cy = cy xor 1; 1 } // CCF
        0xD7 -> if (cy != 0) 1 + skipNext() else 1 // BTST CY
        0xD9 -> executeD9(opcode)
        0xDB -> executeDB(opcode)
        0xDC -> executeDC(opcode)
        0xDD -> executeDD(opcode)
        0xE5 -> { // SRET
            pc = stackPop() shl 8
            pc = pc or ((stackPop() shl 12) and 0x1000)
            pc = pc or stackPop()
            pc = pc or (stackPop() shl 4)
            val sv = stackPop()
            emb = (sv ushr 1) and 0x1
            erb = sv and 0x1
            stackPop()
            pc = pc and romGetMask
            3 + skipNext()
        }
        0xE6 -> { cy = 0; 1 }
        0xE7 -> { cy = 1; 1 }
        in 0xE8..0xEF -> { // CALLS addr11
            stackPush(0)
            stackPush((emb shl 1) or erb)
            stackPush((pc ushr 4) and 0xF)
            stackPush(pc and 0xF)
            stackPush((pc ushr 12) and 0x3)
            stackPush((pc ushr 8) and 0xF)
            pc = opcode and 0x7FF
            3
        }
        0xF4 -> { cy = readBitTarget(opcode); 2 } // LDB CY, bit
        0xF5 -> { cy = cy and readBitTarget(opcode); 2 } // BAND CY, bit
        0xF6 -> { cy = cy or readBitTarget(opcode); 2 } // BOR CY, bit
        0xF7 -> { cy = cy xor readBitTarget(opcode); 2 } // BXOR CY, bit
        0xF8 -> if (readBitTarget(opcode) == 0) 2 + skipNext() else 2 // BTSF bit
        0xF9 -> if (readBitTarget(opcode) != 0) 2 + skipNext() else 2 // BTST bit
        0xFC -> executeFC(opcode) // LDB bit, CY
        0xFD -> executeFD(opcode) // BTSTZ bit
        0xFE -> executeFE(opcode) // BITR bit
        0xFF -> executeFF(opcode) // BITS bit
        else -> 0
    }

    private fun executeD9(opcode: Int): Int {
        return if (((opcode ushr 3) and 0x1) == 0) { // CPSE r, #im
            if (getReg(opcode and 0x7) == ((opcode ushr 4) and 0xF)) 2 + skipNext() else 2
        } else { // LD ra, #im
            setReg(opcode and 0x7, (opcode ushr 4) and 0xF)
            2
        }
    }

    private fun executeDB(opcode: Int): Int {
        return if (((opcode ushr 14) and 0x1) == 0) { // JP addr14
            pc = opcode and 0x3FFF and romGetMask
            1
        } else { // CALL addr14
            stackPush(0)
            stackPush((emb shl 1) or erb)
            stackPush((pc ushr 4) and 0xF)
            stackPush(pc and 0xF)
            stackPush((pc ushr 12) and 0x3)
            stackPush((pc ushr 8) and 0xF)
            pc = opcode and 0x3FFF and romGetMask
            4
        }
    }

    private fun executeDC(opcode: Int): Int = when (val sub = opcode and 0xFF) {
        0x00 -> { setAhlByte(getRp(RP_EA)); 2 }
        0x01 -> {
            val ea = getRp(RP_EA)
            setRp(RP_EA, getAhlByte())
            setAhlByte(ea)
            2
        }
        0x08 -> { setRp(RP_EA, getAhlByte()); 2 }
        0x09 -> if (getRp(RP_EA) == getAhlByte()) 2 + skipNext() else 2
        in 0x10..0x17 -> { val r = sub and 0x6; setRp(r, getRp(r) and getRp(RP_EA)); 2 }
        in 0x18..0x1F -> { setRp(RP_EA, getRp(sub and 0x6) and getRp(RP_EA)); 2 }
        in 0x20..0x27 -> { val r = sub and 0x6; setRp(r, getRp(r) or getRp(RP_EA)); 2 }
        in 0x28..0x2F -> { setRp(RP_EA, getRp(sub and 0x6) or getRp(RP_EA)); 2 }
        in 0x30..0x37 -> { val r = sub and 0x6; setRp(r, getRp(r) xor getRp(RP_EA)); 2 }
        in 0x38..0x3F -> { setRp(RP_EA, getRp(sub and 0x6) xor getRp(RP_EA)); 2 }
        in 0x90..0x97 -> {
            val r = sub and 0x6
            val v = getRp(r) + getRp(RP_EA)
            setRp(r, v and 0xFF)
            if (v > 255) 2 + skipNext() else 2
        }
        in 0x98..0x9F -> {
            val v = getRp(sub and 0x6) + getRp(RP_EA)
            setRp(RP_EA, v and 0xFF)
            if (v > 255) 2 + skipNext() else 2
        }
        in 0xA0..0xA7 -> {
            val r = sub and 0x6
            val v = getRp(r) + getRp(RP_EA) + cy
            setRp(r, v and 0xFF)
            cy = if (v > 255) 1 else 0
            2
        }
        in 0xA8..0xAF -> {
            val v = getRp(sub and 0x6) + getRp(RP_EA) + cy
            setRp(RP_EA, v and 0xFF)
            cy = if (v > 255) 1 else 0
            2
        }
        in 0xB0..0xB7 -> {
            val r = sub and 0x6
            val v = getRp(r) - getRp(RP_EA)
            setRp(r, v and 0xFF)
            if (v < 0) 2 + skipNext() else 2
        }
        in 0xB8..0xBF -> {
            val v = getRp(RP_EA) - getRp(sub and 0x6)
            setRp(RP_EA, v and 0xFF)
            if (v < 0) 2 + skipNext() else 2
        }
        in 0xC0..0xC7 -> {
            val r = sub and 0x6
            val v = getRp(r) - getRp(RP_EA) - cy
            setRp(r, v and 0xFF)
            cy = if (v < 0) 1 else 0
            2
        }
        in 0xC8..0xCF -> {
            val v = getRp(RP_EA) - getRp(sub and 0x6) - cy
            setRp(RP_EA, v and 0xFF)
            cy = if (v < 0) 1 else 0
            2
        }
        in 0xD8..0xDF -> {
            val r = sub and 0x6
            val v = (getRp(r) - 1) and 0xFF
            setRp(r, v)
            if (v == 0xFF) 2 + skipNext() else 2
        }
        in 0xE0..0xE7 -> {
            val r = sub and 0x6
            val ea = getRp(RP_EA)
            setRp(RP_EA, getRp(r))
            setRp(r, ea)
            2
        }
        in 0xE8..0xEF -> if (getRp(RP_EA) == getRp(sub and 0x6)) 2 + skipNext() else 2
        in 0xF0..0xF7 -> { setRp(sub and 0x6, getRp(RP_EA)); 2 }
        in 0xF8..0xFF -> { setRp(RP_EA, getRp(sub and 0x6)); 2 }
        else -> 0
    }

    private fun executeDD(opcode: Int): Int = when (val sub = opcode and 0x7F) {
        in 0x00..0x07 -> { setReg(sub and 0x7, getReg(REG_A)); 2 }
        in 0x08..0x0F -> { setReg(REG_A, getReg(sub and 0x7)); 2 }
        in 0x10..0x1F -> { setReg(REG_A, getReg(REG_A) and (sub and 0xF)); 2 }
        in 0x20..0x2F -> { setReg(REG_A, (getReg(REG_A) or (sub and 0xF)) and 0xF); 2 }
        in 0x30..0x3F -> { setReg(REG_A, (getReg(REG_A) xor (sub and 0xF)) and 0xF); 2 }
        in 0x40..0x4F -> { smb = sub and 0xF; 2 }
        in 0x50..0x53 -> { srb = sub and 0x3; 2 }
        0x60 -> { pc = ((pc and 0xFF00) or (getReg(REG_E) shl 4) or getReg(REG_A)) and romGetMask; 3 }
        0x62 -> {
            val v = (getAhl() + 1) and 0xF
            setAhl(v)
            if (v == 0) 2 + skipNext() else 2
        }
        0x64 -> { pc = ((pc and 0xFF00) or (getReg(REG_W) shl 4) or getReg(REG_X)) and romGetMask; 3 }
        0x66 -> { srb = stackPop() and 0x3; smb = stackPop() and 0xF; 2 }
        0x67 -> { stackPush(smb); stackPush(srb); 2 }
        in 0x68..0x6F -> if (getReg(REG_A) == getReg(sub and 0x7)) 2 + skipNext() else 2
        in 0x70..0x7F -> if (getAhl() == (sub and 0xF)) 2 + skipNext() else 2
        else -> 0
    }

    private fun readBitTarget(opcode: Int): Int = when ((opcode ushr 6) and 0x3) {
        0 -> (getHmem(opcode) ushr ((opcode ushr 4) and 0x3)) and 0x1
        1 -> (getMembAl(opcode) ushr (getReg(REG_L) and 0x3)) and 0x1
        else -> (getMema(opcode) ushr ((opcode ushr 4) and 0x3)) and 0x1
    }

    private fun executeFC(opcode: Int): Int { // LDB bit, CY
        when ((opcode ushr 6) and 0x3) {
            0 -> {
                val b = (opcode ushr 4) and 0x3
                val m = getHmem(opcode)
                setHmem(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
            1 -> {
                val b = getReg(REG_L) and 0x3
                val m = getMembAl(opcode)
                setMembAl(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                val m = getMema(opcode)
                setMema(opcode, if (cy != 0) (m or (1 shl b)) else (m and (1 shl b).inv()))
            }
        }
        return 2
    }

    private fun executeFD(opcode: Int): Int { // BTSTZ bit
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
                val m = getMembAl(opcode)
                if ((m and (1 shl b)) != 0) {
                    setMembAl(opcode, m and (1 shl b).inv())
                    2 + skipNext()
                } else 2
            }
            else -> {
                val b = (opcode ushr 4) and 0x3
                val m = getMema(opcode)
                if ((m and (1 shl b)) != 0) {
                    setMema(opcode, m and (1 shl b).inv())
                    2 + skipNext()
                } else 2
            }
        }
    }

    private fun executeFE(opcode: Int): Int { // BITR bit
        when ((opcode ushr 6) and 0x3) {
            0 -> setHmem(opcode, getHmem(opcode) and (1 shl ((opcode ushr 4) and 0x3)).inv())
            1 -> setMembAl(opcode, getMembAl(opcode) and (1 shl (getReg(REG_L) and 0x3)).inv())
            else -> setMema(opcode, getMema(opcode) and (1 shl ((opcode ushr 4) and 0x3)).inv())
        }
        return 2
    }

    private fun executeFF(opcode: Int): Int { // BITS bit
        when ((opcode ushr 6) and 0x3) {
            0 -> setHmem(opcode, getHmem(opcode) or (1 shl ((opcode ushr 4) and 0x3)))
            1 -> setMembAl(opcode, getMembAl(opcode) or (1 shl (getReg(REG_L) and 0x3)))
            else -> setMema(opcode, getMema(opcode) or (1 shl ((opcode ushr 4) and 0x3)))
        }
        return 2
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

    // --- Binary State Export / Import ("KT2130") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(RAM_SIZE + 256)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(cy); w.putByte(sp)
        w.putByte(emb); w.putByte(smb); w.putByte(erb); w.putByte(srb)
        w.putByte(bcnt); w.putByte(bmod); w.putByte(ist); w.putByte(sk); w.putByte(scmod)
        w.putByte(pasr)
        w.putByte(wmodl); w.putByte(wmodh)
        w.putByte(tmod0l); w.putByte(tmod0h); w.putByte(toe0)
        w.putByte(lmod0); w.putByte(lmod1)
        w.putByte(tcnt0); w.putByte(tref0)
        w.putByte(bsc0); w.putByte(bsc1); w.putByte(bsc2); w.putByte(bsc3)
        w.putByte(ime); w.putByte(ipr); w.putByte(pconMode); w.putByte(pconClock)
        w.putByte(im0); w.putByte(im1); w.putByte(im2)
        w.putByte(int4b); w.putByte(intw); w.putByte(intt0); w.putByte(intp0)
        w.putByte(int01); w.putByte(int2)

        w.putIntArray(portIn0)
        w.putIntArray(portIn1)
        w.putIntArray(portOutLatch)
        w.putByte(port4Tc0Out)
        w.putByte(pumod0); w.putByte(pmg2)
        w.putByte(pm2); w.putByte(pm4); w.putByte(pm5); w.putByte(pm6)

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
            val nEmb = r.getByte() and 1
            val nSmb = r.getByte() and 0xF
            val nErb = r.getByte() and 1
            val nSrb = r.getByte() and 3
            val nBcnt = r.getByte() and 0xFF
            val nBmod = r.getByte() and 7
            val nIst = r.getByte() and 3
            val nSk = r.getByte() and 7
            val nScmod = r.getByte() and 0x9
            val nPasr = r.getByte() and 0x1F
            val nWmodl = r.getByte() and 0xF
            val nWmodh = r.getByte() and 0xB
            val nTmod0l = r.getByte() and 0xC
            val nTmod0h = r.getByte() and 7
            val nToe0 = r.getByte() and 0x4
            val nLmod0 = r.getByte() and 0xF
            val nLmod1 = r.getByte() and 0xF
            val nTcnt0 = r.getByte() and 0xFF
            val nTref0 = r.getByte() and 0xFF
            val nBsc0 = r.getByte() and 0xF
            val nBsc1 = r.getByte() and 0xF
            val nBsc2 = r.getByte() and 0xF
            val nBsc3 = r.getByte() and 0xF
            val nIme = r.getByte() and 1
            val nIpr = r.getByte() and 7
            val nPconMode = r.getByte() and 3
            val nPconClock = r.getByte() and 3
            val nIm0 = r.getByte() and 0xF
            val nIm1 = r.getByte() and 1
            val nIm2 = r.getByte() and 3
            val nInt4b = r.getByte() and 0xF
            val nIntw = r.getByte() and 0xF
            val nIntt0 = r.getByte() and 0xF
            val nIntp0 = r.getByte() and 0xF
            val nInt01 = r.getByte() and 0xF
            val nInt2 = r.getByte() and 0xF

            val nPortIn0 = IntArray(PORT_COUNT)
            val nPortIn1 = IntArray(PORT_COUNT)
            val nPortOut = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPortIn0) || !r.readIntArrayInto(nPortIn1) || !r.readIntArrayInto(nPortOut)) {
                return false
            }
            val nPort4Tc0 = r.getByte() and 0xF
            val nPumod0 = r.getByte() and 0xFF
            val nPmg2 = r.getByte() and 0xF
            val nPm2 = r.getByte() and 0xF
            val nPm4 = r.getByte() and 0xF
            val nPm5 = r.getByte() and 0xF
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
            emb = nEmb; smb = nSmb; erb = nErb; srb = nSrb
            bcnt = nBcnt; bmod = nBmod; ist = nIst; sk = nSk; scmod = nScmod
            pasr = nPasr
            wmodl = nWmodl; wmodh = nWmodh
            tmod0l = nTmod0l; tmod0h = nTmod0h; toe0 = nToe0
            lmod0 = nLmod0; lmod1 = nLmod1
            tcnt0 = nTcnt0; tref0 = nTref0
            bsc0 = nBsc0; bsc1 = nBsc1; bsc2 = nBsc2; bsc3 = nBsc3
            ime = nIme; ipr = nIpr; pconMode = nPconMode; pconClock = nPconClock
            im0 = nIm0; im1 = nIm1; im2 = nIm2
            int4b = nInt4b; intw = nIntw; intt0 = nIntt0; intp0 = nIntp0
            int01 = nInt01; int2 = nInt2

            System.arraycopy(nPortIn0, 0, portIn0, 0, PORT_COUNT)
            System.arraycopy(nPortIn1, 0, portIn1, 0, PORT_COUNT)
            System.arraycopy(nPortOut, 0, portOutLatch, 0, PORT_COUNT)
            port4Tc0Out = nPort4Tc0
            pumod0 = nPumod0; pmg2 = nPmg2
            pm2 = nPm2; pm4 = nPm4; pm5 = nPm5; pm6 = nPm6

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
        private const val STATE_MAGIC = "KT2130"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val RAM_SIZE = 0x1F00
        private const val VRAM_OFFSET = 0x1400
        private const val VRAM_SIZE = 256
        private const val SOUND_CHANNEL = 0

        private val BASIC_TIMER_DIV = intArrayOf(1 shl 12, 1 shl 12, 1 shl 12, 1 shl 9, 1 shl 9, 1 shl 7, 1 shl 7, 1 shl 5)
        private val WATCH_TIMER_DIV = intArrayOf(1 shl 14, 1 shl 7)
        private val TIMER_T0_DIV = intArrayOf(0, 0, 0, 0, 1 shl 10, 1 shl 6, 1 shl 4, 1)
        private val MAIN_CLOCK_DIV = intArrayOf(64, 64, 8, 4)
        private const val WATCH_TIMER_MAIN_CLOCK_DIV = 128

        private const val PCC_MODE_NORMAL = 0

        private const val RP_EA = 0
        private const val RP_HL = 2
        private const val RP_WX = 4
        private const val RP_YZ = 6

        private const val REG_A = 0
        private const val REG_E = 1
        private const val REG_L = 2
        private const val REG_H = 3
        private const val REG_X = 4
        private const val REG_W = 5

        private const val VRQ_INT4B = 1
        private const val VRQ_INT4 = 1
        private const val VRQ_INT0 = 2
        private const val VRQ_INT1 = 3
        private const val VRQ_INTP0 = 4
        private const val VRQ_INTT0 = 5

        private const val IO_WMODl_SUB_CLOCK = 0x1
        private const val IO_WMODl_WATCH_FAST_MODE = 0x2
        private const val IO_WMODl_WATCH_ENABLE = 0x4

        private const val IO_INT4B_IRQBT = 0x1
        private const val IO_INT4B_IEBT = 0x2
        private const val IO_INT4B_IRQ4 = 0x4
        private const val IO_INT4B_IE4 = 0x8
        private const val IO_INTW_IRQW = 0x1
        private const val IO_INTW_IEW = 0x2
        private const val IO_INTT0_IRQT0 = 0x1
        private const val IO_INTT0_IET0 = 0x2
        private const val IO_INTP0_IRQP0 = 0x1
        private const val IO_INTP0_IEP0 = 0x2
        private const val IO_INT01_IRQ0 = 0x1
        private const val IO_INT01_IE0 = 0x2
        private const val IO_INT01_IRQ1 = 0x4
        private const val IO_INT01_IE1 = 0x8
        private const val IO_INT2_IRQ2 = 0x1
        private const val IO_INT2_IE2 = 0x2

        private const val IO_TMOD0h_CP = 0x7
        private const val IO_TMOD0l_CLEAR = 0x8
        private const val IO_TMOD0l_ENABLE = 0x4

        private const val IO_TOE0_TOE0 = 0x4
        private const val IO_PUMOD0_PUR1 = 0x1
        private const val IO_PUMOD0_PUR2 = 0x2
        private const val IO_PUMOD0_PUR4 = 0x4
        private const val IO_PUMOD0_PUR5 = 0x8
        private const val IO_PUMOD0_PUR6 = 0x8
        private const val IO_LMOD1_P0PULLUP = 0x1

        private const val IO_PMG1L_PM2 = 0xC
        private const val IO_PMG2_PM4 = 0x1
        private const val IO_PMG2_PM5 = 0x2

        private const val IO_SCMOD_DISABLE_FX = 0x8
        private const val IO_SCMOD_SELECT_FXT = 0x1

        private const val PORT_MODE_INPUT = 0
        private const val PORT4_TC0_OUT_PIN = 0x2

        private const val IO_IM0_FALLING_EDGE = 0x1
        private const val IO_IM0_ANY_EDGE = 0x2
        private const val IO_IM0_IGNORED = 0x3
        private const val IO_IM1_FALLING_EDGE = 0x1
        private const val IO_IM1_ANY_EDGE = 0x2
        private const val IO_IM1_IGNORED = 0x3
        private const val IO_IM0_NOISE_ELIM_DISABLE = 0x4
        private const val IO_IM2_KR2KR3 = 2
        private const val IO_IM2_KR0TOKR3 = 3

        private const val PORT_0 = 0
        private const val PORT_1 = 1
        private const val PORT_2 = 2
        private const val PORT_4 = 3
        private const val PORT_5 = 4
        private const val PORT_6 = 5
        const val PORT_COUNT = 6

        private val INSTR_SIZE = IntArray(256) { b ->
            when (b) {
                0x79,
                0x81, 0x83, 0x85, 0x87, 0x89, 0x8C,
                in 0x90..0x9F,
                0xC0, 0xC1, 0xC2, 0xC3, 0xC9, 0xCA, 0xCD, 0xCE, 0xCF,
                0xD0, 0xD1, 0xD2, 0xD3, 0xD9, 0xDC, 0xDD,
                0xE0, 0xE1, 0xE2, 0xE3, in 0xE8..0xEF,
                0xF0, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8, 0xF9, 0xFC, 0xFD, 0xFE, 0xFF -> 2
                0xDB -> 3
                else -> 1
            }
        }

        fun portId(name: String): Int = when (name.uppercase(Locale.US)) {
            "PORT0" -> PORT_0
            "PORT1" -> PORT_1
            "PORT2" -> PORT_2
            "PORT4" -> PORT_4
            "PORT5" -> PORT_5
            "PORT6" -> PORT_6
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            @Suppress("UNUSED_PARAMETER") maskOptions: JSONObject,
            peripherals: JSONObject
        ): KS57C21308Core {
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

            return KS57C21308Core(
                rom = romBytes,
                clockHz = clockHz,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections
            )
        }
    }
}
