package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject
import java.io.File

/**
 * 100% pure-Kotlin (ART) opcode-accurate Generalplus GPL191X / Sunplus SPL61X (6502-derived) core
 * (Tamagotchi Mini 2017, Digimon D-Tector US v2, Digimon D-Power EU 1.01).
 */
class GPL191XCore internal constructor(
    rom: ByteArray,
    override val clockHz: Long,
    pullupExt: IntArray,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnections: List<DirectConnectionBinding> = emptyList(),
    private val svgOutputs: List<SvgOutputBinding> = emptyList(),
    private val eepromConfig: EepromConfig? = null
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

    internal data class EepromConfig(
        val path: String?,
        val size: Int,
        val hwAddress: Int,
        val hwMask: Int,
        val port: Int,
        val sdaMask: Int,
        val sclMask: Int
    )

    override val isClockSyncSupported: Boolean = true

    // Unified ROM + RAM + DPRAM buffer matching GPL191X.py self._mem
    private val memSize = maxOf(rom.size, DPRAM_OFFSET + DPRAM_SIZE)
    private val mem = ByteArray(memSize).also { dst ->
        System.arraycopy(rom, 0, dst, 0, rom.size)
    }
    private val memMask = if (memSize > 0 && (memSize and (memSize - 1)) == 0) memSize - 1 else 0

    // CPU registers
    private var pc = 0
    private var a = 0
    private var x = 0
    private var y = 0
    private var sp = 0

    // Status flags
    private var nf = 0
    private var vf = 0
    private var bf = 0
    private var df = 0
    private var ifFlag = 0
    private var zf = 0
    private var cf = 0

    private var cpuEnbl = 1
    private var bank = 0
    private var wakeupCtrl = 0
    private var wakeupReq = 0
    private var enterSleep = 0
    private var timeBase = 0
    private var timerCtrl = 0
    private var clkCpuCtrl = 0
    private var cpuDiv = SFR_CPU_DIV_DEFAULT
    private var clk32kEnable = 0x80

    // Ports (AB=0, CD=1, EF=2)
    private val pullupExt = pullupExt.copyOf(PORT_COUNT)
    private val pdir = IntArray(PORT_COUNT)
    private val platch = IntArray(PORT_COUNT)
    private val portInput0 = IntArray(PORT_COUNT)
    private val portInput1 = IntArray(PORT_COUNT)

    // Interrupts & misc SFRs
    private var ioCtrl = 0
    private var intCtrl = 0
    private var intClear = 0
    private var ireq = 0
    private var nmiCtrl = 0
    private var audioCh0Ctrl = 0
    private var audioCh0Data = 0
    private var audioCh1Ctrl = 0
    private var audioCh1Data = 0
    private var lcdCtrl = 0

    // Timers
    private val subClockDiv = clockHz.toDouble() / SUB_CLOCK.toDouble()
    private val t64hzStep = subClockDiv * (SUB_CLOCK / 64).toDouble()
    private val t128hzStep = subClockDiv * (SUB_CLOCK / 128).toDouble()
    private val t2kStep = subClockDiv * (SUB_CLOCK / 2048).toDouble()

    private var tm0Counter = 0.0
    private var tm0Div = 0.0
    private var tm1Counter = 0.0
    private var tm1Div = 0.0
    private var t64hzCounter = 0.0
    private var t64hz = 0
    private var t128hzCounter = 0.0
    private var t2kCounter = 0.0

    private var tm0 = 0
    private var tm0Preload = 0
    private var tm0Load = 0
    private var tm1 = 0
    private var tm1Preload = 0
    private var tm1Load = 0

    // Audio (GPL191Xsound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)
    private val sndEnvelope = DoubleArray(2)
    private val sndToggleState = IntArray(2) { 1 }

    // Execution counters
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Peripherals
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }
    private val svgOutputStates = HashMap<String, Boolean>(svgOutputs.size)

    // Optional HT24LCXX I2C EEPROM
    private var eepromMem: ByteArray = ByteArray(0)
    private var eepromState = EE_IDLE
    private var eepromBitCount = 0
    private var eepromCurrAddr = 0
    private var eepromScl = 1
    private var eepromSda = 1
    private var eepromAckPhase = false
    private var eepromRxByte = 0
    private var eepromTxByte = 0
    private var eepromDirty = false

    init {
        if (eepromConfig != null && eepromConfig.size > 0) {
            eepromMem = ByteArray(eepromConfig.size) { 0xFF.toByte() }
            val path = eepromConfig.path
            if (!path.isNullOrEmpty()) {
                try {
                    val f = File(path)
                    if (f.isFile && f.canRead()) {
                        val loaded = f.readBytes()
                        val copyLen = minOf(loaded.size, eepromMem.size)
                        System.arraycopy(loaded, 0, eepromMem, 0, copyLen)
                    }
                } catch (_: Exception) {
                }
            }
        }
        reset()
    }

    private fun readMemRaw(addr: Int): Int {
        return if (memMask != 0) {
            mem[addr and memMask].toInt() and 0xFF
        } else {
            val idx = addr % memSize
            mem[if (idx < 0) idx + memSize else idx].toInt() and 0xFF
        }
    }

    private fun getRomAddr(addr: Int): Int {
        return (addr and 0x7FFF) or (bank * (addr and 0x8000))
    }

    private fun readRomBanked(addr: Int): Int = readMemRaw(getRomAddr(addr))

    override fun reset() {
        tm0Counter = 0.0
        tm0Div = 0.0
        tm1Counter = 0.0
        tm1Div = 0.0
        t64hzCounter = 0.0
        t64hz = 0
        t128hzCounter = 0.0
        t2kCounter = 0.0
        tm0 = 0
        tm0Preload = 0
        tm0Load = 0
        tm1 = 0
        tm1Preload = 0
        tm1Load = 0

        pc = 0
        a = 0
        x = 0
        y = 0
        sp = 0
        setPs(0x04)

        cpuEnbl = 1
        bank = 0
        wakeupCtrl = 0
        wakeupReq = 0
        enterSleep = 0
        timeBase = 0
        timerCtrl = 0
        clkCpuCtrl = 0
        cpuDiv = SFR_CPU_DIV_DEFAULT
        clk32kEnable = 0x80

        pdir.fill(0)
        platch.fill(0)

        ioCtrl = 0
        intCtrl = 0
        intClear = 0
        ireq = 0
        nmiCtrl = 0
        audioCh0Ctrl = 0
        audioCh0Data = 0
        audioCh1Ctrl = 0
        audioCh1Data = 0
        lcdCtrl = 0

        sndEnvelope[0] = 0.0
        sndEnvelope[1] = 0.0
        sndToggleState[0] = 1
        sndToggleState[1] = 1
        audioQueue.clear()
        cycleCarry = 0.0

        pc = (readMemRaw(VADDR_RESET + 1) shl 8) or readMemRaw(VADDR_RESET)
    }

    // --- Sound (GPL191Xsound) ---

    private fun soundSetData(channel: Int, ctrl: Int, data: Int) {
        val d = data and 0xFF
        if ((ctrl and SFR_AUDIO_CTRL_TONE_MODE) != 0) {
            sndEnvelope[channel] = d.toDouble() / 255.0
            if (d == 0) {
                audioQueue.emitStop(channel, totalCycles)
            }
        } else {
            if (d != 0) {
                val amplitude = (d.toDouble() / 128.0) - 1.0
                audioQueue.emitTone(channel, 0.0, amplitude, totalCycles)
            } else {
                audioQueue.emitStop(channel, totalCycles)
            }
        }
    }

    private fun soundTone(channel: Int, div: Double) {
        val env = sndEnvelope[channel]
        if (env != 0.0 && div > 0.0) {
            audioQueue.emitTone(
                channel = channel,
                freq = clockHz.toDouble() / div,
                amplitude = sndToggleState[channel].toDouble() * env,
                cycleStamp = totalCycles
            )
        }
    }

    private fun soundStop(channel: Int) {
        audioQueue.emitStop(channel, totalCycles)
    }

    private fun updateAudioDiv() {
        if ((timerCtrl and SFR_TIMER_CTRL_ENABLE) != 0 &&
            (audioCh0Ctrl and SFR_AUDIO_CTRL_AUDIO_ENBL) != 0 &&
            (audioCh0Ctrl and SFR_AUDIO_CTRL_TONE_MODE) != 0
        ) {
            val div = tm0Div * (0x10000 - tm0Preload).toDouble() * 2.0
            soundTone(0, div)
        } else {
            soundStop(0)
        }

        if ((timerCtrl and SFR_TIMER_CTRL_ENABLE) != 0 &&
            (audioCh1Ctrl and SFR_AUDIO_CTRL_AUDIO_ENBL) != 0 &&
            (audioCh1Ctrl and SFR_AUDIO_CTRL_TONE_MODE) != 0
        ) {
            val div = tm1Div * (0x10000 - tm1Preload).toDouble() * 2.0
            soundTone(1, div)
        } else {
            soundStop(1)
        }
    }

    // --- Ports & Peripherals ---

    private fun portRead(port: Int): Int {
        val dir = pdir[port]
        return ((dir.inv() and (portInput1[port] or (pullupExt[port] and portInput0[port].inv()))) or
            (dir and platch[port])) and 0xFF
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
        val ee = eepromConfig
        if (ee != null && port == ee.port) {
            eepromOnPortChanged(ee, value)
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

        if (port == PORT_CD) {
            if ((prevPort and 0x02) > (portRead(port) and 0x02)) {
                ireq = ireq or SFR_INT_CTRL_EXT
            }
            updateTimersDiv()
        }
        if (port == PORT_EF) {
            if ((portRead(port) and mask) != 0) {
                wakeupReq = wakeupReq or (SFR_WAKEUP_CTRL_EXT and wakeupCtrl)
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

    // --- Optional HT24LCXX EEPROM ---

    private fun eepromOnPortChanged(ee: EepromConfig, maskVal: Int) {
        val newScl = if ((maskVal and ee.sclMask) != 0) 1 else 0
        val newSda = if ((maskVal and ee.sdaMask) != 0) 1 else 0
        val oldScl = eepromScl
        val oldSda = eepromSda
        eepromScl = newScl
        eepromSda = newSda

        if (oldScl == 1 && newScl == 1) {
            if (oldSda == 1 && newSda == 0) {
                eepromState = EE_ADDR_BYTE
                eepromBitCount = 0
                eepromRxByte = 0
                eepromAckPhase = false
                pinHandler(ee.port, ee.sdaMask, -1)
                return
            } else if (oldSda == 0 && newSda == 1) {
                eepromState = EE_IDLE
                eepromAckPhase = false
                pinHandler(ee.port, ee.sdaMask, -1)
                if (eepromDirty) flushEepromToDisk()
                return
            }
        }

        if (eepromState == EE_IDLE) return

        if (oldScl == 0 && newScl == 1) {
            when (eepromState) {
                EE_ADDR_BYTE, EE_WORD_ADDR, EE_WRITE_DATA -> {
                    if (eepromAckPhase) {
                        eepromAckPhase = false
                    } else {
                        eepromRxByte = ((eepromRxByte shl 1) or newSda) and 0xFF
                        eepromBitCount++
                    }
                }
                EE_READ_DATA -> {
                    if (eepromAckPhase) {
                        if (newSda == 0) {
                            eepromCurrAddr = (eepromCurrAddr + 1) % eepromMem.size
                            eepromTxByte = eepromMem[eepromCurrAddr].toInt() and 0xFF
                            eepromBitCount = 0
                            eepromAckPhase = false
                        } else {
                            eepromState = EE_IDLE
                            eepromAckPhase = false
                        }
                    } else {
                        eepromBitCount++
                    }
                }
            }
        } else if (oldScl == 1 && newScl == 0) {
            when (eepromState) {
                EE_ADDR_BYTE -> {
                    if (eepromBitCount == 8) {
                        val ctrlByte = eepromRxByte
                        if ((ctrlByte and ee.hwMask) == (ee.hwAddress and ee.hwMask)) {
                            val pageBits = (ctrlByte ushr 1) and 0x07
                            val isRead = (ctrlByte and 0x01) != 0
                            eepromCurrAddr = ((pageBits * EE_PAGE_SIZE) or (eepromCurrAddr and 0xFF)) % eepromMem.size
                            eepromAckPhase = true
                            eepromBitCount = 0
                            eepromRxByte = 0
                            pinHandler(ee.port, ee.sdaMask, 0)
                            if (isRead) {
                                eepromState = EE_READ_DATA
                                eepromTxByte = eepromMem[eepromCurrAddr].toInt() and 0xFF
                            } else {
                                eepromState = EE_WORD_ADDR
                            }
                        } else {
                            eepromState = EE_IDLE
                            pinHandler(ee.port, ee.sdaMask, -1)
                        }
                    } else if (!eepromAckPhase) {
                        pinHandler(ee.port, ee.sdaMask, -1)
                    }
                }
                EE_WORD_ADDR -> {
                    if (eepromBitCount == 8) {
                        val pageBase = eepromCurrAddr and 0xFF00
                        eepromCurrAddr = (pageBase or (eepromRxByte and 0xFF)) % eepromMem.size
                        eepromAckPhase = true
                        eepromBitCount = 0
                        eepromRxByte = 0
                        eepromState = EE_WRITE_DATA
                        pinHandler(ee.port, ee.sdaMask, 0)
                    } else if (!eepromAckPhase) {
                        pinHandler(ee.port, ee.sdaMask, -1)
                    }
                }
                EE_WRITE_DATA -> {
                    if (eepromBitCount == 8) {
                        eepromMem[eepromCurrAddr] = eepromRxByte.toByte()
                        eepromDirty = true
                        val pageStart = eepromCurrAddr and (EE_WRITE_PAGE_SIZE - 1).inv()
                        eepromCurrAddr = pageStart or ((eepromCurrAddr + 1) and (EE_WRITE_PAGE_SIZE - 1))
                        eepromAckPhase = true
                        eepromBitCount = 0
                        eepromRxByte = 0
                        pinHandler(ee.port, ee.sdaMask, 0)
                    } else if (!eepromAckPhase) {
                        pinHandler(ee.port, ee.sdaMask, -1)
                    }
                }
                EE_READ_DATA -> {
                    if (eepromBitCount == 8) {
                        eepromAckPhase = true
                        pinHandler(ee.port, ee.sdaMask, -1)
                    } else if (!eepromAckPhase) {
                        val bit = (eepromTxByte ushr (7 - eepromBitCount)) and 1
                        pinHandler(ee.port, ee.sdaMask, bit)
                    }
                }
            }
        }
    }

    private fun flushEepromToDisk() {
        val path = eepromConfig?.path
        if (path.isNullOrEmpty() || eepromMem.isEmpty()) return
        try {
            val f = File(path)
            f.parentFile?.mkdirs()
            f.writeBytes(eepromMem)
            eepromDirty = false
        } catch (_: Exception) {
        }
    }

    // --- Timers ---

    private fun updateTimersDiv() {
        tm1Div = if ((timerCtrl and SFR_TIMER_CTRL_TM1_32K) != 0) subClockDiv else 1.0

        tm0Div = 0.0
        if ((timerCtrl and SFR_TIMER_CTRL_TM0_COUNTER_MODE) != 0) {
            val srcB = timerCtrl and SFR_TIMER_CTRL_CNT0_SRCB_MASK
            val srcA = timerCtrl and SFR_TIMER_CTRL_CNT0_SRCA_MASK
            val tbH = timeBase and SFR_TIMEBASE_H_MASK

            when (srcA) {
                SFR_TIMER_CTRL_CNT0_SRCA_CLK32 -> {
                    when {
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_VDD -> tm0Div = subClockDiv
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_TIMEBASEH ->
                            tm0Div = subClockDiv * (SUB_CLOCK / 64).toDouble() * SFR_TIMEBASE_H_TBL[tbH].toDouble()
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_CLK128 ->
                            tm0Div = subClockDiv * (SUB_CLOCK / 128).toDouble()
                        (portRead(PORT_CD) and 0x02) != 0 ->
                            tm0Div = subClockDiv
                    }
                }
                SFR_TIMER_CTRL_CNT0_SRCA_ROSC -> {
                    when {
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_VDD -> tm0Div = 1.0
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_TIMEBASEH ->
                            tm0Div = (SUB_CLOCK / 64).toDouble() * SFR_TIMEBASE_H_TBL[tbH].toDouble()
                        srcB == SFR_TIMER_CTRL_CNT0_SRCB_CLK128 ->
                            tm0Div = (SUB_CLOCK / 128).toDouble()
                        (portRead(PORT_CD) and 0x02) != 0 ->
                            tm0Div = 1.0
                    }
                }
                SFR_TIMER_CTRL_CNT0_SRCA_VDD -> {
                    when (srcB) {
                        SFR_TIMER_CTRL_CNT0_SRCB_TIMEBASEH ->
                            tm0Div = (SUB_CLOCK / 64).toDouble() * SFR_TIMEBASE_H_TBL[tbH].toDouble()
                        SFR_TIMER_CTRL_CNT0_SRCB_CLK128 ->
                            tm0Div = (SUB_CLOCK / 128).toDouble()
                    }
                }
                else -> { // SFR_TIMER_CTRL_CNT0_SRCA_CD0
                    if ((portRead(PORT_CD) and 0x01) != 0) {
                        when (srcB) {
                            SFR_TIMER_CTRL_CNT0_SRCB_TIMEBASEH ->
                                tm0Div = (SUB_CLOCK / 64).toDouble() * SFR_TIMEBASE_H_TBL[tbH].toDouble()
                            SFR_TIMER_CTRL_CNT0_SRCB_CLK128 ->
                                tm0Div = (SUB_CLOCK / 128).toDouble()
                            SFR_TIMER_CTRL_CNT0_SRCB_VDD -> {
                                tm0++
                                if (tm0 > 0xFFFF) {
                                    tm0 = tm0Preload
                                    ireq = ireq or SFR_INT_CTRL_TIMER0
                                    wakeupReq = wakeupReq or (SFR_WAKEUP_CTRL_TIMER0 and wakeupCtrl)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            tm0Div = if ((timerCtrl and SFR_TIMER_CTRL_TM0_TIMER1) != 0) {
                tm1Div * (0x10000 - tm1Preload).toDouble()
            } else {
                1.0
            }
        }

        updateAudioDiv()
    }

    private fun timersClock(execCycles: Double) {
        if ((timerCtrl and SFR_TIMER_CTRL_ENABLE) != 0) {
            if (tm0Div > 0.0) {
                tm0Counter -= execCycles
                while (tm0Counter <= 0.0) {
                    tm0Counter += tm0Div
                    tm0++
                    if (tm0 > 0xFFFF) {
                        tm0 = tm0Preload
                        ireq = ireq or SFR_INT_CTRL_TIMER0
                        wakeupReq = wakeupReq or (SFR_WAKEUP_CTRL_TIMER0 and wakeupCtrl)
                    }
                }
            }

            if (tm1Div > 0.0) {
                tm1Counter -= execCycles
                while (tm1Counter <= 0.0) {
                    tm1Counter += tm1Div
                    tm1++
                    if (tm1 > 0xFFFF) {
                        tm1 = tm1Preload
                        if ((nmiCtrl and SFR_NMI_CTRL_TIMER1) == 0) {
                            nmi()
                        } else {
                            ireq = ireq or SFR_INT_CTRL_TIMER1
                        }
                    }
                }
            }
        }

        t64hzCounter -= execCycles
        while (t64hzCounter <= 0.0) {
            t64hzCounter += t64hzStep
            t64hz++

            val tbH = timeBase and SFR_TIMEBASE_H_MASK
            if ((t64hz and SFR_TIMEBASE_H_TBL[tbH]) == 0) {
                ireq = ireq or SFR_INT_CTRL_TIME_BASEH
                wakeupReq = wakeupReq or (SFR_WAKEUP_CTRL_TIME_BASEH and wakeupCtrl)
            }

            val tbL = (timeBase and SFR_TIMEBASE_L_MASK) ushr SFR_TIMEBASE_L_SHIFT
            if ((t64hz and SFR_TIMEBASE_L_TBL[tbL]) == 0) {
                ireq = ireq or SFR_INT_CTRL_TIME_BASEL
                wakeupReq = wakeupReq or (SFR_WAKEUP_CTRL_TIME_BASEL and wakeupCtrl)
            }
        }

        t128hzCounter -= execCycles
        while (t128hzCounter <= 0.0) {
            t128hzCounter += t128hzStep
            ireq = ireq or SFR_INT_CTRL_CLK128
        }

        t2kCounter -= execCycles
        while (t2kCounter <= 0.0) {
            t2kCounter += t2kStep
            ireq = ireq or SFR_INT_CTRL_CLK2K
        }
    }

    // --- Interrupts ---

    private fun irq() {
        writeMem(sp or STACK_PAGE, pc ushr 8)
        sp = (sp - 1) and 0xFF
        writeMem(sp or STACK_PAGE, pc and 0xFF)
        sp = (sp - 1) and 0xFF
        writeMem(sp or STACK_PAGE, getPs())
        sp = (sp - 1) and 0xFF
        ifFlag = 1
        val addr = VADDR_IRQ or (bank * (pc and 0x8000))
        pc = (readMemRaw(addr + 1) shl 8) or readMemRaw(addr)
    }

    private fun nmi() {
        if (cpuEnbl != 0) {
            writeMem(sp or STACK_PAGE, pc ushr 8)
            sp = (sp - 1) and 0xFF
            writeMem(sp or STACK_PAGE, pc and 0xFF)
            sp = (sp - 1) and 0xFF
            writeMem(sp or STACK_PAGE, getPs())
            sp = (sp - 1) and 0xFF
            val addr = VADDR_NMI or (bank * (pc and 0x8000))
            pc = (readMemRaw(addr + 1) shl 8) or readMemRaw(addr)
        }
    }

    // --- Memory & SFRs ---

    private fun writeMem(addr: Int, rawValue: Int) {
        val v = rawValue and 0xFF
        if (addr >= CPU_RAM_OFFSET && addr < DPRAM_OFFSET + DPRAM_SIZE) {
            val idx = if (memMask != 0) addr and memMask else addr % memSize
            mem[idx] = v.toByte()
        } else if (addr < CPU_RAM_OFFSET) {
            writeSfr(addr, v)
        }
    }

    private fun readMem(addr: Int): Int {
        return if (addr >= CPU_RAM_OFFSET) {
            readRomBanked(addr)
        } else {
            readSfr(addr)
        }
    }

    private fun readSfr(addr: Int): Int = when (addr) {
        0x02 -> portRead(PORT_AB)
        0x03 -> portRead(PORT_CD)
        0x04 -> portRead(PORT_EF)
        0x07 -> bank
        0x08 -> wakeupReq
        0x0A -> t64hz and 0xFF
        0x0D -> ireq
        0x12 -> tm1 and 0xFF
        0x13 -> (tm1 ushr 8) and 0xFF
        0x15 -> tm0 and 0xFF
        0x16 -> (tm0 ushr 8) and 0xFF
        0x1A -> audioCh0Ctrl
        0x1B -> audioCh1Ctrl
        else -> 0
    }

    private fun writeSfr(addr: Int, value: Int) {
        when (addr) {
            0x00 -> {
                pdir[PORT_CD] = value
                emitPortChanged(PORT_CD)
                updateTimersDiv()
            }
            0x01 -> {
                pdir[PORT_AB] = value
                emitPortChanged(PORT_AB)
            }
            0x02 -> {
                platch[PORT_AB] = value
                emitPortChanged(PORT_AB)
            }
            0x03 -> {
                platch[PORT_CD] = value
                emitPortChanged(PORT_CD)
                updateTimersDiv()
            }
            0x04 -> {
                platch[PORT_EF] = value
                emitPortChanged(PORT_EF)
            }
            0x06 -> {
                // Preserves Tamagotchi Mini 2017 EF.0 input mask from GPL191X.py
                pdir[PORT_EF] = value and 0xFE
                emitPortChanged(PORT_EF)
            }
            0x07 -> bank = value and 0x07
            0x08 -> {
                wakeupCtrl = value
                wakeupReq = wakeupReq and value
            }
            0x09 -> {
                enterSleep = value
                cpuEnbl = 0
            }
            0x0A -> {
                timeBase = value
                updateTimersDiv()
            }
            0x0B -> {
                timerCtrl = value
                updateTimersDiv()
            }
            0x0C -> clk32kEnable = value
            0x0D -> {
                intCtrl = value
                ireq = 0
            }
            0x10 -> {
                audioCh0Data = value
                soundSetData(0, audioCh0Ctrl, value)
                updateAudioDiv()
            }
            0x11 -> {
                audioCh1Data = value
                soundSetData(1, audioCh1Ctrl, value)
                updateAudioDiv()
            }
            0x12 -> tm1Preload = (tm1Preload and 0xFF00) or value
            0x13 -> {
                tm1Preload = (tm1Preload and 0xFF) or (value shl 8)
                tm1 = tm1Preload
            }
            0x14 -> tm1Load = value
            0x15 -> tm0Preload = (tm0Preload and 0xFF00) or value
            0x16 -> {
                tm0Preload = (tm0Preload and 0xFF) or (value shl 8)
                tm0 = tm0Preload
            }
            0x17 -> tm0Load = value
            0x18 -> {
                intClear = value
                ireq = ireq and value.inv()
            }
            0x19 -> nmiCtrl = value
            0x1A -> {
                audioCh0Ctrl = value
                updateAudioDiv()
            }
            0x1B -> {
                audioCh1Ctrl = value
                updateAudioDiv()
            }
            0x1F -> {
                clkCpuCtrl = value
                cpuDiv = 2 shl (value and 0x03)
            }
            0x20 -> lcdCtrl = value
        }
    }

    // --- Processor Status & ALU Helpers ---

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
            val execCycles: Double
            if (cpuEnbl != 0) {
                val curPc = pc
                pc = (curPc + 1) and 0xFFFF
                val opcode = readRomBanked(curPc)
                execCycles = (executeOpcode(opcode) * cpuDiv).toDouble()
                instrCounter++
                timersClock(execCycles)
                if (ifFlag == 0 && (ireq and intCtrl) != 0 && opcode != 0x58) {
                    irq()
                }
            } else {
                execCycles = subClockDiv
                if ((wakeupCtrl and wakeupReq) != 0) {
                    cpuEnbl = 1
                    cpuDiv = SFR_CPU_DIV_DEFAULT
                }
                if (clk32kEnable != 0) {
                    timersClock(execCycles)
                }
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
            0x05 -> { a = a or readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x06 -> {
                val zp = readMem(pc); val nv = readMem(zp) shl 1
                writeMem(zp, nv and 0xFF); pc = (pc + 1) and 0xFFFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if ((nv and 0xFF) == 0) 1 else 0; cf = if (nv > 0xFF) 1 else 0; 5
            }
            0x08 -> { writeMem(sp or STACK_PAGE, getPs()); sp = (sp - 1) and 0xFF; 3 } // PHP
            0x09 -> { a = a or readMem(pc); pc = (pc + 1) and 0xFFFF; setNz(a); 2 }
            0x0A -> {
                val nv = a shl 1; a = nv and 0xFF
                nf = if ((nv and 0x80) != 0) 1 else 0; zf = if (a == 0) 1 else 0; cf = (nv ushr 8) and 1; 2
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
                writeMem(sp or STACK_PAGE, retPc ushr 8); sp = (sp - 1) and 0xFF
                writeMem(sp or STACK_PAGE, retPc and 0xFF); sp = (sp - 1) and 0xFF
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
            0x28 -> { sp = (sp + 1) and 0xFF; setPs(readMem(sp or STACK_PAGE)); 4 } // PLP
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
                sp = (sp + 1) and 0xFF; setPs(readMem(sp or STACK_PAGE))
                sp = (sp + 1) and 0xFF; pc = readMem(sp or STACK_PAGE)
                sp = (sp + 1) and 0xFF; pc = pc or (readMem(sp or STACK_PAGE) shl 8); 6
            }
            0x41 -> { a = a xor readMem(readIndXAddr()); pc = (pc + 1) and 0xFFFF; setNz(a); 4 }
            0x45 -> { a = a xor readMem(readMem(pc)); pc = (pc + 1) and 0xFFFF; setNz(a); 3 }
            0x46 -> {
                val addr = readMem(pc); val prev = readMem(addr)
                writeMem(addr, prev ushr 1); pc = (pc + 1) and 0xFFFF
                nf = 0; zf = if ((prev and 0xFE) == 0) 1 else 0; cf = prev and 1; 5
            }
            0x48 -> { writeMem(sp or STACK_PAGE, a); sp = (sp - 1) and 0xFF; 3 } // PHA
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
                sp = (sp + 1) and 0xFF; pc = readMem(sp or STACK_PAGE)
                sp = (sp + 1) and 0xFF; pc = (pc or (readMem(sp or STACK_PAGE) shl 8))
                pc = (pc + 1) and 0xFFFF; 6
            }
            0x61 -> { adc(readMem(readIndXAddr())); pc = (pc + 1) and 0xFFFF; 6 }
            0x65 -> { adc(readMem(readMem(pc))); pc = (pc + 1) and 0xFFFF; 3 }
            0x66 -> {
                val zp = readMem(pc); pc = (pc + 1) and 0xFFFF
                val prev = readMem(zp); writeMem(zp, (prev ushr 1) or (cf shl 7))
                nf = cf; zf = if (((prev and 0xFE) or cf) == 0) 1 else 0; cf = prev and 1; 5
            }
            0x68 -> { sp = (sp + 1) and 0xFF; a = readMem(sp or STACK_PAGE); setNz(a); 4 } // PLA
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
            0x81 -> { writeMem(readIndXAddr(), a); pc = (pc + 1) and 0xFFFF; 6 }
            0x84 -> { writeMem(readMem(pc), y); pc = (pc + 1) and 0xFFFF; 3 }
            0x85 -> { writeMem(readMem(pc), a); pc = (pc + 1) and 0xFFFF; 3 }
            0x86 -> { writeMem(readMem(pc), x); pc = (pc + 1) and 0xFFFF; 3 }
            0x88 -> { y = (y - 1) and 0xFF; setNz(y); 2 } // DEY
            0x8A -> { a = x; setNz(a); 2 } // TXA
            0x8C -> { writeMem(readAbsAddr(), y); pc = (pc + 2) and 0xFFFF; 4 }
            0x8D -> { writeMem(readAbsAddr(), a); pc = (pc + 2) and 0xFFFF; 4 }
            0x8E -> { writeMem(readAbsAddr(), x); pc = (pc + 2) and 0xFFFF; 4 }
            0x90 -> branch(cf == 0) // BCC
            0x91 -> {
                val base = readIndYBase(); writeMem((base + y) and 0xFFFF, a); pc = (pc + 1) and 0xFFFF; 6
            }
            0x94 -> { writeMem((readMem(pc) + x) and 0xFF, y); pc = (pc + 1) and 0xFFFF; 4 }
            0x95 -> { writeMem((readMem(pc) + x) and 0xFF, a); pc = (pc + 1) and 0xFFFF; 4 }
            0x96 -> { writeMem((readMem(pc) + y) and 0xFF, x); pc = (pc + 1) and 0xFFFF; 4 }
            0x98 -> { a = y; setNz(a); 2 } // TYA
            0x99 -> { writeMem((readAbsAddr() + y) and 0xFFFF, a); pc = (pc + 2) and 0xFFFF; 5 }
            0x9A -> { sp = x; 2 } // TXS
            0x9D -> { writeMem((readAbsAddr() + x) and 0xFFFF, a); pc = (pc + 2) and 0xFFFF; 5 }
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
        return if (clk32kEnable != 0 && (lcdCtrl and SFR_LCD_CTRL_ON) != 0) {
            mem.copyOfRange(DPRAM_OFFSET, DPRAM_OFFSET + DPRAM_SIZE)
        } else {
            EMPTY_DPRAM.copyOf()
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
        if (mem.size <= 0x99) return false to "Mini 2017 RAM unavailable"
        // Exact TamaNest main/classic_game.c:1053-1065 Tamagotchi Mini 2017 (GPL191X) RAM addresses:
        // $0097 = half-seconds (0..119), $0098 = minutes (0..59), $0099 = hours (0..23)
        if (!force) {
            if (totalCycles < 100_000L) return false to "Waiting for Mini 2017 boot"
            val curHalfSec = mem[0x97].toInt() and 0xFF
            val curMin = mem[0x98].toInt() and 0xFF
            val curHr = mem[0x99].toInt() and 0xFF
            if (curHalfSec >= 120 || curMin >= 60 || curHr >= 24) {
                return false to "Waiting for Mini 2017 clock initialization"
            }
        }
        val hr = ((hour24 % 24) + 24) % 24
        val mn = ((minute % 60) + 60) % 60
        val sc = ((second % 60) + 60) % 60
        mem[0x97] = (sc * 2).toByte()
        mem[0x98] = mn.toByte()
        mem[0x99] = hr.toByte()
        val h12 = if (hr % 12 == 0) 12 else hr % 12
        val ampm = if (hr >= 12) "PM" else "AM"
        return true to "Synced Mini 2017 clock to $h12:${"%02d".format(mn)} $ampm"
    }

    // --- Binary State Export / Import ("KTGPL19") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(2048)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(a); w.putByte(x); w.putByte(y); w.putByte(sp)
        w.putByte(getPs())
        w.putByte(cpuEnbl); w.putByte(bank)
        w.putByte(wakeupCtrl); w.putByte(wakeupReq); w.putByte(enterSleep)
        w.putByte(timeBase); w.putByte(timerCtrl); w.putByte(clkCpuCtrl)
        w.putByte(cpuDiv); w.putByte(clk32kEnable)

        w.putIntArray(pdir)
        w.putIntArray(platch)

        w.putByte(ioCtrl); w.putByte(intCtrl); w.putByte(intClear); w.putByte(ireq)
        w.putByte(nmiCtrl)
        w.putByte(audioCh0Ctrl); w.putByte(audioCh0Data)
        w.putByte(audioCh1Ctrl); w.putByte(audioCh1Data)
        w.putByte(lcdCtrl)

        w.putDouble(tm0Counter); w.putDouble(tm0Div)
        w.putDouble(tm1Counter); w.putDouble(tm1Div)
        w.putDouble(t64hzCounter); w.putInt(t64hz)
        w.putDouble(t128hzCounter); w.putDouble(t2kCounter)
        w.putInt(tm0); w.putInt(tm0Preload); w.putByte(tm0Load)
        w.putInt(tm1); w.putInt(tm1Preload); w.putByte(tm1Load)

        w.putDoubleArray(sndEnvelope)
        w.putIntArray(sndToggleState)
        w.putLong(instrCounter)

        // RAM + DPRAM slice (0x0040..0x037F)
        w.putBytes(mem.copyOfRange(CPU_RAM_OFFSET, DPRAM_OFFSET + DPRAM_SIZE))

        w.putInt(eepromMem.size)
        if (eepromMem.isNotEmpty()) {
            w.putBytes(eepromMem)
            w.putInt(eepromState); w.putInt(eepromBitCount); w.putInt(eepromCurrAddr)
            w.putInt(eepromScl); w.putInt(eepromSda); w.putBool(eepromAckPhase)
            w.putInt(eepromRxByte); w.putInt(eepromTxByte)
        }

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
            val nCpuEnbl = r.getByte() and 1
            val nBank = r.getByte() and 0x07
            val nWakeCtrl = r.getByte(); val nWakeReq = r.getByte(); val nEnterSleep = r.getByte()
            val nTimeBase = r.getByte(); val nTimerCtrl = r.getByte(); val nClkCpuCtrl = r.getByte()
            val nCpuDiv = r.getByte().coerceAtLeast(1)
            val nClk32k = r.getByte()

            val nPdir = IntArray(PORT_COUNT)
            val nPlatch = IntArray(PORT_COUNT)
            if (!r.readIntArrayInto(nPdir) || !r.readIntArrayInto(nPlatch)) return false

            val nIoCtrl = r.getByte(); val nIntCtrl = r.getByte(); val nIntClear = r.getByte(); val nIreq = r.getByte()
            val nNmiCtrl = r.getByte()
            val nCh0Ctrl = r.getByte(); val nCh0Data = r.getByte()
            val nCh1Ctrl = r.getByte(); val nCh1Data = r.getByte()
            val nLcd = r.getByte()

            val nTm0Cnt = r.getDouble(); val nTm0Div = r.getDouble()
            val nTm1Cnt = r.getDouble(); val nTm1Div = r.getDouble()
            val nT64Cnt = r.getDouble(); val nT64 = r.getInt()
            val nT128Cnt = r.getDouble(); val nT2kCnt = r.getDouble()
            val nTm0 = r.getInt() and 0xFFFF; val nTm0Pre = r.getInt() and 0xFFFF; val nTm0Load = r.getByte()
            val nTm1 = r.getInt() and 0xFFFF; val nTm1Pre = r.getInt() and 0xFFFF; val nTm1Load = r.getByte()

            val nEnv = DoubleArray(2)
            val nTog = IntArray(2)
            if (!r.readDoubleArrayInto(nEnv) || !r.readIntArrayInto(nTog)) return false
            val nInstr = r.getLong()

            val ramSliceSize = (DPRAM_OFFSET + DPRAM_SIZE) - CPU_RAM_OFFSET
            val nRamSlice = ByteArray(ramSliceSize)
            if (!r.readBytesInto(nRamSlice)) return false

            val eeSize = r.getInt()
            var nEeMem: ByteArray? = null
            var nEeState = EE_IDLE; var nEeBit = 0; var nEeAddr = 0
            var nEeScl = 1; var nEeSda = 1; var nEeAck = false; var nEeRx = 0; var nEeTx = 0
            if (eeSize > 0) {
                if (eeSize > 1 shl 20) return false
                val tmp = ByteArray(eeSize)
                if (!r.readBytesInto(tmp)) return false
                nEeMem = tmp
                nEeState = r.getInt(); nEeBit = r.getInt(); nEeAddr = r.getInt()
                nEeScl = r.getInt(); nEeSda = r.getInt(); nEeAck = r.getBool()
                nEeRx = r.getInt() and 0xFF; nEeTx = r.getInt() and 0xFF
            }

            pc = nPc; a = nA; x = nX; y = nY; sp = nSp
            setPs(nPs)
            cpuEnbl = nCpuEnbl; bank = nBank
            wakeupCtrl = nWakeCtrl; wakeupReq = nWakeReq; enterSleep = nEnterSleep
            timeBase = nTimeBase; timerCtrl = nTimerCtrl; clkCpuCtrl = nClkCpuCtrl
            cpuDiv = nCpuDiv; clk32kEnable = nClk32k

            System.arraycopy(nPdir, 0, pdir, 0, PORT_COUNT)
            System.arraycopy(nPlatch, 0, platch, 0, PORT_COUNT)
            portInput0.fill(0)
            portInput1.fill(0)
            matrixInput.clearPressed()

            ioCtrl = nIoCtrl; intCtrl = nIntCtrl; intClear = nIntClear; ireq = nIreq
            nmiCtrl = nNmiCtrl
            audioCh0Ctrl = nCh0Ctrl; audioCh0Data = nCh0Data
            audioCh1Ctrl = nCh1Ctrl; audioCh1Data = nCh1Data
            lcdCtrl = nLcd

            tm0Counter = nTm0Cnt; tm0Div = nTm0Div
            tm1Counter = nTm1Cnt; tm1Div = nTm1Div
            t64hzCounter = nT64Cnt; t64hz = nT64
            t128hzCounter = nT128Cnt; t2kCounter = nT2kCnt
            tm0 = nTm0; tm0Preload = nTm0Pre; tm0Load = nTm0Load
            tm1 = nTm1; tm1Preload = nTm1Pre; tm1Load = nTm1Load

            sndEnvelope[0] = nEnv[0]; sndEnvelope[1] = nEnv[1]
            sndToggleState[0] = if (nTog[0] >= 0) 1 else -1
            sndToggleState[1] = if (nTog[1] >= 0) 1 else -1
            instrCounter = nInstr

            System.arraycopy(nRamSlice, 0, mem, CPU_RAM_OFFSET, ramSliceSize)

            if (nEeMem != null && eepromMem.isNotEmpty()) {
                val copyLen = minOf(nEeMem.size, eepromMem.size)
                System.arraycopy(nEeMem, 0, eepromMem, 0, copyLen)
                eepromState = nEeState; eepromBitCount = nEeBit
                eepromCurrAddr = nEeAddr % eepromMem.size
                eepromScl = nEeScl; eepromSda = nEeSda; eepromAckPhase = nEeAck
                eepromRxByte = nEeRx; eepromTxByte = nEeTx
                eepromDirty = true
                flushEepromToDisk()
            }

            cycleCarry = 0.0
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTGPL19"
        private const val STATE_VERSION = 1

        private const val SUB_CLOCK = 32768
        private const val STACK_PAGE = 0x100

        private const val VADDR_NMI = 0x7FFA
        private const val VADDR_RESET = 0x7FFC
        private const val VADDR_IRQ = 0x7FFE

        private const val SFR_TIMER_CTRL_ENABLE = 0x80
        private const val SFR_TIMER_CTRL_TM0_COUNTER_MODE = 0x10
        private const val SFR_TIMER_CTRL_TM0_TIMER1 = 0x20
        private const val SFR_TIMER_CTRL_TM1_32K = 0x40

        private const val SFR_TIMER_CTRL_CNT0_SRCB_MASK = 0x0C
        private const val SFR_TIMER_CTRL_CNT0_SRCB_VDD = 0x04
        private const val SFR_TIMER_CTRL_CNT0_SRCB_TIMEBASEH = 0x08
        private const val SFR_TIMER_CTRL_CNT0_SRCB_CLK128 = 0x0C
        private const val SFR_TIMER_CTRL_CNT0_SRCA_MASK = 0x03
        private const val SFR_TIMER_CTRL_CNT0_SRCA_VDD = 0x01
        private const val SFR_TIMER_CTRL_CNT0_SRCA_ROSC = 0x02
        private const val SFR_TIMER_CTRL_CNT0_SRCA_CLK32 = 0x03

        private const val SFR_WAKEUP_CTRL_EXT = 0x01
        private const val SFR_WAKEUP_CTRL_TIME_BASEL = 0x02
        private const val SFR_WAKEUP_CTRL_TIMER0 = 0x04
        private const val SFR_WAKEUP_CTRL_TIME_BASEH = 0x08

        private const val SFR_INT_CTRL_EXT = 0x01
        private const val SFR_INT_CTRL_CLK2K = 0x02
        private const val SFR_INT_CTRL_CLK128 = 0x04
        private const val SFR_INT_CTRL_TIME_BASEL = 0x08
        private const val SFR_INT_CTRL_TIME_BASEH = 0x10
        private const val SFR_INT_CTRL_TIMER1 = 0x20
        private const val SFR_INT_CTRL_TIMER0 = 0x40

        private const val SFR_NMI_CTRL_TIMER1 = 0x01

        private const val SFR_TIMEBASE_L_MASK = 0x80
        private const val SFR_TIMEBASE_L_SHIFT = 7
        private const val SFR_TIMEBASE_H_MASK = 0x03

        private val SFR_TIMEBASE_H_TBL = intArrayOf(0x0F, 0x07, 0x03, 0x01)
        private val SFR_TIMEBASE_L_TBL = intArrayOf(0x1F, 0x3F)

        private const val SFR_AUDIO_CTRL_AUDIO_ENBL = 0x80
        private const val SFR_AUDIO_CTRL_TONE_MODE = 0x40

        private const val SFR_CPU_DIV_DEFAULT = 0x02
        private const val SFR_LCD_CTRL_ON = 0x02

        private const val CPU_RAM_OFFSET = 0x40
        private const val DPRAM_OFFSET = 0x300
        private const val DPRAM_SIZE = 0x80
        private val EMPTY_DPRAM = ByteArray(DPRAM_SIZE)

        // HT24LCXX constants
        private const val EE_PAGE_SIZE = 256
        private const val EE_WRITE_PAGE_SIZE = 16
        private const val EE_IDLE = 0
        private const val EE_ADDR_BYTE = 1
        private const val EE_WORD_ADDR = 2
        private const val EE_WRITE_DATA = 3
        private const val EE_READ_DATA = 4

        internal const val PORT_AB = 0
        internal const val PORT_CD = 1
        internal const val PORT_EF = 2
        internal const val PORT_COUNT = 3
        internal const val PORT_RES = 3

        internal fun portId(name: String): Int = when (name) {
            "AB" -> PORT_AB
            "CD" -> PORT_CD
            "EF" -> PORT_EF
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): GPL191XCore {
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

            val eepromConfig = peripherals.optJSONObject("HT24LCXX")?.let { ee ->
                val path = ee.optString("path", "").takeIf { it.isNotEmpty() && !ee.isNull("path") }
                val size = ee.optInt("size", 0)
                val port = portId(ee.optString("port", ""))
                if (size > 0 && port in 0 until PORT_COUNT) {
                    EepromConfig(
                        path = path,
                        size = size,
                        hwAddress = ee.optInt("hw_address", 0xA0) and 0xFF,
                        hwMask = ee.optInt("hw_mask", 0xF0) and 0xFF,
                        port = port,
                        sdaMask = ee.optInt("SDA", 0) and 0xFF,
                        sclMask = ee.optInt("SCL", 0) and 0xFF
                    )
                } else null
            }

            return GPL191XCore(
                rom = romBytes,
                clockHz = clockHz,
                pullupExt = pullupExt,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections,
                svgOutputs = svgOutputs,
                eepromConfig = eepromConfig
            )
        }
    }
}
