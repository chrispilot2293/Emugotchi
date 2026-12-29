package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Elan EM73000 4-bit core
 * (ES88 8-in-1, E33 2-in-1, MiniPets 8-in-1, Hitorikko Chicken / Dinosaur).
 */
class EM73000Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    private val p0Pullup: Int,
    private val p7Pullup: Int,
    private val p8Pullup: Int,
    private val p0Wakeup: Int,
    private val p8Wakeup: Int,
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

    // Memory (4-bit nibbles 0..15)
    private val ram = ByteArray(RAM_SIZE)

    // CPU registers
    private var acc = 0
    private var pc = 0
    private var sp = 0xC
    private var dp = 0
    private var hl = 0

    // Flags
    private var ei = 0
    private var cf = 0
    private var zf = 0
    private var sf = 1

    // Timers & interrupts
    private var timerA = 0
    private var timerB = 0
    private var il = 0
    private var imask = 0

    private var timerACounter = 0
    private var timerBCounter = 0
    private var timeBaseCounter = 0

    private var ramBank = 0
    private var rtiStack = false

    // I/O ports
    private var p0 = 0
    private var p4 = 0xF
    private var p5 = 0
    private var p6 = 0
    private var p7 = 0
    private var p8 = 0
    private var p9 = 0
    private var p16 = 0
    private var p23 = 0xF
    private var p24 = 0xF
    private var p25 = 0
    private var p27 = 0
    private var p28 = 0
    private var p29 = 0
    private var p30 = 0

    // Sound (EM73000sound)
    private val audioQueue = ClassicAudioQueue(clockHz)
    private var sndBasicFreqDiv = 0
    private var sndFreqDiv = 0
    private var sndMode = 0

    // Counters
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0L

    // Peripherals
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }
    private val svgOutputStates = HashMap<String, Boolean>(svgOutputs.size)

    init {
        internalReset()
    }

    private fun readRom(addr: Int): Int {
        if (romSize == 0) return 0
        return if (romMask != 0) {
            rom[addr and romMask].toInt() and 0xFF
        } else {
            val idx = addr % romSize
            rom[if (idx < 0) idx + romSize else idx].toInt() and 0xFF
        }
    }

    private fun readRomWordBe(addr: Int): Int {
        return (readRom(addr) shl 8) or readRom(addr + 1)
    }

    private fun internalReset() {
        acc = 0
        pc = 0
        sp = 0xC
        dp = 0
        hl = 0

        ei = 0
        cf = 0
        zf = 0
        sf = 1

        timerA = 0
        timerB = 0
        il = 0
        imask = 0

        ram.fill(0)

        p0 = p0Pullup and 0xF
        p4 = 0xF
        p5 = 0
        p6 = 0
        p7 = p7Pullup and 0xF
        p8 = p8Pullup and 0xF
        p9 = 0
        p16 = 0
        p23 = 0xF
        p24 = 0xF
        p25 = 0
        p27 = 0
        p28 = 0
        p29 = 0
        p30 = 0

        timerACounter = 0
        timerBCounter = 0
        timeBaseCounter = 0

        ramBank = 0
        rtiStack = false

        sndBasicFreqDiv = 0
        sndFreqDiv = 0
        sndMode = 0
        audioQueue.emitStop(SND_CHANNEL, totalCycles)
    }

    override fun reset() {
        internalReset()
        instrCounter = 0L
        cycleCarry = 0L
        audioQueue.clear()
        matrixInput.clearPressed()
    }

    // --- Sound (EM73000sound) ---

    private fun soundUpdate() {
        if (sndMode != SND_MODE_DISABLE && sndFreqDiv > 1 && sndBasicFreqDiv > 0) {
            val freq = SND_BASIC_FREQ / sndBasicFreqDiv.toDouble() / sndFreqDiv.toDouble() / 2.0
            audioQueue.emitTone(
                channel = SND_CHANNEL,
                freq = freq,
                amplitude = SND_SQUARENESS_FACTOR,
                cycleStamp = totalCycles,
                noise = sndMode != SND_MODE_TONE
            )
        } else {
            audioQueue.emitStop(SND_CHANNEL, totalCycles)
        }
    }

    // --- I/O Ports ---

    private fun emitPortChanged(port: Int, value: Int) {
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
                    val active = ((value and so.mask) != 0) == (so.activeLevel != 0)
                    svgOutputStates[so.elementId] = active
                }
            }
        }
    }

    private fun getIo(port: Int): Int = when (port) {
        0 -> p0
        4 -> p4
        7 -> p7
        8 -> p8
        9 -> p9
        else -> 0
    }

    private fun setIo(port: Int, rawValue: Int) {
        val value = rawValue and 0xF
        when (port) {
            4 -> {
                p4 = value
                emitPortChanged(PORT_P4, value)
            }
            5 -> {
                p5 = value
                emitPortChanged(PORT_P5, value)
            }
            6 -> {
                p6 = value
                emitPortChanged(PORT_P6, value)
            }
            9 -> {
                ramBank = if ((value and P9_RAM_BANK) != 0) 256 else 0
                p9 = value
                emitPortChanged(PORT_P9, value)
            }
            16 -> {
                p16 = value
                if ((value and P16_SE) != 0) {
                    timeBaseCounter = TIME_BASE_DIV[p25 and 0xF]
                    p27 = 0
                }
            }
            23 -> {
                p23 = value
                sndFreqDiv = ((p24 shl 4) or value) + 1
                soundUpdate()
            }
            24 -> {
                p24 = value
                sndFreqDiv = ((value shl 4) or p23) + 1
                soundUpdate()
            }
            25 -> {
                timeBaseCounter = TIME_BASE_DIV[value]
                p25 = value
            }
            27 -> p27 = value
            28 -> {
                p28 = value
                timerACounter = TIMER_DIV[value and P28_IPSA]
            }
            29 -> {
                p29 = value
                timerBCounter = TIMER_DIV[value and P29_IPSB]
            }
            30 -> {
                sndBasicFreqDiv = 1 shl ((value and P30_BFREQ) ushr 2)
                sndMode = value and P30_SMODE
                soundUpdate()
                p30 = value
            }
        }
    }

    // --- Pins & Input ---
    // Note: in EM73000 configs, direct_input "mask" is the pin index (0..3).

    private fun pinHandler(port: Int, pin: Int, level: Int) {
        if (level >= 0) {
            pinSet(port, pin, if (level != 0) 1 else 0)
        } else {
            pinRelease(port, pin)
        }
    }

    private fun pinSet(port: Int, pin: Int, level: Int) {
        val bit = pin and 3
        val pinMask = 1 shl bit
        when (port) {
            PORT_P0 -> {
                val prevP0 = p0
                p0 = ((p0 and pinMask.inv()) or (level shl bit)) and 0xF
                if ((p0Wakeup and prevP0 and pinMask) != 0 && (p0 and pinMask) == 0) {
                    p16 = p16 and P16_SE.inv()
                }
            }
            PORT_P7 -> {
                p7 = ((p7 and pinMask.inv()) or (level shl bit)) and 0xF
            }
            PORT_P8 -> {
                val prevP8 = p8
                p8 = ((p8 and pinMask.inv()) or (level shl bit)) and 0xF
                if ((p8Wakeup and prevP8 and pinMask) != 0 && (p8 and pinMask) == 0) {
                    p16 = p16 and P16_SE.inv()
                }
                if ((prevP8 and pinMask) != 0 && (p8 and pinMask) == 0) {
                    if (bit == 0) il = il or (1 shl INT1_ID)
                    if (bit == 2) il = il or (1 shl INT0_ID)
                }
            }
        }
    }

    private fun pinRelease(port: Int, pin: Int) {
        val bit = pin and 3
        val pinMask = 1 shl bit
        when (port) {
            PORT_P0 -> {
                val prevP0 = p0
                p0 = ((p0 and pinMask.inv()) or (p0Pullup and pinMask)) and 0xF
                if ((p0Wakeup and prevP0 and pinMask) != 0 && (p0 and pinMask) == 0) {
                    p16 = p16 and P16_SE.inv()
                }
            }
            PORT_P7 -> {
                p7 = ((p7 and pinMask.inv()) or (p7Pullup and pinMask)) and 0xF
            }
            PORT_P8 -> {
                val prevP8 = p8
                p8 = ((p8 and pinMask.inv()) or (p8Pullup and pinMask)) and 0xF
                if ((p8Wakeup and prevP8 and pinMask) != 0 && (p8 and pinMask) == 0) {
                    p16 = p16 and P16_SE.inv()
                }
                if ((prevP8 and pinMask) != 0 && (p8 and pinMask) == 0) {
                    if (bit == 0) il = il or (1 shl INT1_ID)
                    if (bit == 2) il = il or (1 shl INT0_ID)
                }
            }
            PORT_RES -> {
                internalReset()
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

    // --- RAM Access ---

    private fun writeRam(index: Int, rawValue: Int) {
        val i = index and 0xFF
        val v = rawValue and 0xF
        when {
            i < 0xF4 -> {
                val addr = ramBank + i
                if (addr < RAM_SIZE) ram[addr] = v.toByte()
            }
            i == 0xF4 -> timerA = (timerA and 0xFF0) or v
            i == 0xF5 -> timerA = (timerA and 0xF0F) or (v shl 4)
            i == 0xF6 -> timerA = (timerA and 0x0FF) or (v shl 8)
            i == 0xF8 -> timerB = (timerB and 0xFF0) or v
            i == 0xF9 -> timerB = (timerB and 0xF0F) or (v shl 4)
            i == 0xFA -> timerB = (timerB and 0x0FF) or (v shl 8)
            i == 0xFC -> dp = (dp and 0xFF0) or v
            i == 0xFD -> dp = (dp and 0xF0F) or (v shl 4)
            i == 0xFE -> dp = (dp and 0x0FF) or (v shl 8)
            i == 0xFF -> sp = v
            else -> {
                val addr = ramBank + i
                if (addr < RAM_SIZE) ram[addr] = v.toByte()
            }
        }
    }

    private fun readRam(index: Int): Int {
        val i = index and 0xFF
        if (i >= 0xF4) {
            when (i) {
                0xF4 -> return timerA and 0x00F
                0xF5 -> return (timerA ushr 4) and 0x00F
                0xF6 -> return (timerA ushr 8) and 0x00F
                0xF8 -> return timerB and 0x00F
                0xF9 -> return (timerB ushr 4) and 0x00F
                0xFA -> return (timerB ushr 8) and 0x00F
                0xFC -> return dp and 0x00F
                0xFD -> return (dp ushr 4) and 0x00F
                0xFE -> return (dp ushr 8) and 0x00F
                0xFF -> return sp
            }
        }
        val addr = ramBank + i
        return if (addr < RAM_SIZE) ram[addr].toInt() and 0xF else 0
    }

    // --- Timers & Interrupts ---

    private fun processTimers(execCycles: Int) {
        if ((p28 and P28_TMSA) == 0x8) {
            timerACounter -= execCycles
            if (timerACounter <= 0) {
                timerACounter += TIMER_DIV[p28 and P28_IPSA]
                timerA = (timerA + 1) and 0xFFF
                if (timerA == 0) {
                    il = il or (1 shl TRGA_ID)
                }
            }
        }

        if ((p29 and P29_TMSB) == 0x8) {
            timerBCounter -= execCycles
            if (timerBCounter <= 0) {
                timerBCounter += TIMER_DIV[p29 and P29_IPSB]
                timerB = (timerB + 1) and 0xFFF
                if (timerB == 0) {
                    il = il or (1 shl TRGB_ID)
                }
            }
        }

        val tbDiv = TIME_BASE_DIV[p25 and 0xF]
        if (tbDiv > 0) {
            timeBaseCounter -= execCycles
            if (timeBaseCounter <= 0) {
                timeBaseCounter += tbDiv
                il = il or (1 shl TBI_ID)
            }
        }
    }

    private fun processInterrupt() {
        val active = il and MASK2IL[imask and 0xF]
        if (active == 0) return
        for (id in 0 until 6) {
            val mask = 0x20 ushr id
            if ((active and mask) != 0) {
                val curPc = pc
                val stackIdx = STACK_OFFSET + (sp shl 2)
                ram[stackIdx] = (((cf and 1) shl 3) or ((zf and 1) shl 2) or ((sf and 1) shl 1) or ((curPc ushr 12) and 1)).toByte()
                ram[stackIdx + 1] = ((curPc ushr 8) and 0xF).toByte()
                ram[stackIdx + 2] = ((curPc ushr 4) and 0xF).toByte()
                ram[stackIdx + 3] = (curPc and 0xF).toByte()
                sp = (sp - 1) and 0xF
                pc = INT_ENTRYS[5 - id]
                sf = 1
                ei = 0
                il = il and mask.inv()
                rtiStack = true
                return
            }
        }
    }

    // --- Execution ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles - cycleCarry

        while (remaining > 0L) {
            val execCycles: Int
            if ((p16 and P16_SE) == 0) {
                if (ei != 0) {
                    processInterrupt()
                }
                val opcode = readRom(pc)
                execCycles = executeOpcode(opcode)
                instrCounter++
                processTimers(execCycles)
            } else {
                execCycles = WARMUP_TIME[p16 and P16_SWWT]
            }
            totalCycles += execCycles.toDouble()
            remaining -= execCycles.toLong()
        }
        cycleCarry = -remaining
    }

    private fun executeOpcode(opcode: Int): Int {
        return when {
            opcode < 0x40 -> { // SBR a
                pc = (pc + 1) and 0x1FFF
                if (sf != 0) {
                    pc = (pc and 0x1FC0) or (opcode and 0x3F)
                }
                sf = 1
                8
            }
            opcode < 0x48 -> { // LCALL a
                val retPc = pc + 2
                val stackIdx = STACK_OFFSET + (sp shl 2)
                ram[stackIdx] = ((retPc ushr 12) and 1).toByte()
                ram[stackIdx + 1] = ((retPc ushr 8) and 0xF).toByte()
                ram[stackIdx + 2] = ((retPc ushr 4) and 0xF).toByte()
                ram[stackIdx + 3] = (retPc and 0xF).toByte()
                pc = ((opcode and 0x07) shl 8) or readRom((pc + 1) and 0x1FFF)
                sp = (sp - 1) and 0xF
                16
            }
            opcode < 0x80 -> executeMid(opcode)
            opcode < 0x90 -> { // LDL k
                hl = (hl and 0xF0) or (opcode and 0xF)
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xA0 -> { // LDH k
                hl = (hl and 0x0F) or ((opcode and 0xF) shl 4)
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xB0 -> { // STDMI k
                writeRam(hl, opcode and 0xF)
                hl = (hl and 0xF0) or ((hl + 1) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr != 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xC0 -> { // CMPIA k
                val k = opcode and 0xF
                cf = if (k >= acc) 1 else 0
                zf = if (k == acc) 1 else 0
                sf = 1 - zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xD0 -> { // LBR a
                pc = (pc + 2) and 0x1FFF
                if (sf != 0) {
                    val a = ((opcode shl 8) or readRom((pc - 1) and 0x1FFF)) and 0x0FFF
                    pc = (pc and 0x1000) or a
                }
                sf = 1
                16
            }
            opcode < 0xE0 -> { // LDIA k
                acc = opcode and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xF0 -> { // SCALL a
                val retPc = pc + 1
                val stackIdx = STACK_OFFSET + (sp shl 2)
                ram[stackIdx] = ((retPc ushr 12) and 1).toByte()
                ram[stackIdx + 1] = ((retPc ushr 8) and 0xF).toByte()
                ram[stackIdx + 2] = ((retPc ushr 4) and 0xF).toByte()
                ram[stackIdx + 3] = (retPc and 0xF).toByte()
                sp = (sp - 1) and 0xF
                val n = opcode and 0xF
                pc = if (n == 0) 0x86 else (n * 8 + 6)
                16
            }
            opcode < 0xF4 -> { // CLM b
                val b = opcode and 3
                writeRam(hl, readRam(hl) and (1 shl b).inv())
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xF8 -> { // SEM b
                val b = opcode and 3
                writeRam(hl, readRam(hl) or (1 shl b))
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            opcode < 0xFC -> { // TFA b
                val b = opcode and 3
                sf = if ((acc and (1 shl b)) == 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            else -> { // 0xFC..0xFF: TFM b
                val b = opcode and 3
                sf = if ((readRam(hl) and (1 shl b)) == 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
        }
    }

    private fun executeMid(opcode: Int): Int {
        return when (opcode) {
            0x48 -> { // STD k, y
                val ky = readRom((pc + 1) and 0x1FFF)
                ram[ky and 0xF] = ((ky ushr 4) and 0xF).toByte()
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x49 -> { // ADD k, y
                val ky = readRom((pc + 1) and 0x1FFF)
                val k = (ky ushr 4) and 0xF
                val y = ky and 0xF
                val v = ((ram[y].toInt() and 0xF) + k) and 0xF
                ram[y] = v.toByte()
                zf = if (v == 0) 1 else 0
                sf = if (v >= k) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x4A -> { // OUT k, p
                val kp = readRom((pc + 1) and 0x1FFF)
                setIo(kp and 0xF, (kp ushr 4) and 0xF)
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x4B -> { // CMP k, y
                val ky = readRom((pc + 1) and 0x1FFF)
                val k = (ky ushr 4) and 0xF
                val ry = ram[ky and 0xF].toInt() and 0xF
                cf = if (k >= ry) 1 else 0
                zf = if (k == ry) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x4C -> { // EXHL x
                val x = readRom((pc + 1) and 0x1FFF) and 0xFF
                val tmp = hl
                hl = (readRam(x + 1) shl 4) or readRam(x)
                writeRam(x, tmp and 0xF)
                writeRam(x + 1, (tmp ushr 4) and 0xF)
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x4D -> { // RTI
                sp = (sp + 1) and 0xF
                val s = STACK_OFFSET + (sp shl 2)
                val r0 = ram[s].toInt() and 0xF
                val r1 = ram[s + 1].toInt() and 0xF
                val r2 = ram[s + 2].toInt() and 0xF
                val r3 = ram[s + 3].toInt() and 0xF
                pc = ((r0 and 1) shl 12) or (r1 shl 8) or (r2 shl 4) or r3
                if (rtiStack) {
                    rtiStack = false
                    cf = if ((r0 and 8) != 0) 1 else 0
                    zf = if ((r0 and 4) != 0) 1 else 0
                    sf = if ((r0 and 2) != 0) 1 else 0
                }
                ei = 1
                16
            }
            0x4E -> { // LDHL x
                val x = readRom((pc + 1) and 0x1FFF) and 0xFF
                hl = (readRam(x + 1) shl 4) or readRam(x)
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x4F -> { // RET
                sp = (sp + 1) and 0xF
                val s = STACK_OFFSET + (sp shl 2)
                val r0 = ram[s].toInt() and 0xF
                val r1 = ram[s + 1].toInt() and 0xF
                val r2 = ram[s + 2].toInt() and 0xF
                val r3 = ram[s + 3].toInt() and 0xF
                pc = ((r0 and 1) shl 12) or (r1 shl 8) or (r2 shl 4) or r3
                16
            }
            0x50 -> { // RLCA
                val ncf = if ((acc and 8) != 0) 1 else 0
                acc = ((acc shl 1) and 0xE) or (cf and 1)
                cf = ncf
                zf = if (acc == 0) 1 else 0
                sf = 1 - ncf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x51 -> { // RRCA
                val ncf = acc and 1
                acc = ((acc ushr 1) and 0x7) or ((cf shl 3) and 0x8)
                cf = ncf
                zf = if (acc == 0) 1 else 0
                sf = 1 - ncf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x52 -> { // TTCFS
                sf = cf
                cf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x53 -> { // TFCFC
                sf = 1 - cf
                cf = 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x55 -> { // SLBR1 a
                pc = (pc + 3) and 0x1FFF
                if (sf != 0) {
                    pc = 0x1000 or (readRomWordBe((pc - 2) and 0x1FFF) and 0x0FFF)
                }
                sf = 1
                24
            }
            0x56 -> { // NOP
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x57 -> { // SLBR0 a
                pc = (pc + 3) and 0x1FFF
                if (sf != 0) {
                    pc = readRomWordBe((pc - 2) and 0x1FFF) and 0x0FFF
                }
                sf = 1
                24
            }
            0x58 -> { // EXAM
                val tmp = acc
                acc = readRam(hl)
                writeRam(hl, tmp)
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x59 -> { // STAM
                writeRam(hl, acc)
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5A -> { // LDAM
                acc = readRam(hl)
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5B -> { // TZS
                sf = zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5C -> { // DECA
                acc = (acc - 1) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = if (acc != 15) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5D -> { // DECM
                val v = (readRam(hl) - 1) and 0xF
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = if (v != 15) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5E -> { // INCA
                acc = (acc + 1) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = if (acc != 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x5F -> { // INCM
                val v = (readRam(hl) + 1) and 0xF
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = if (v != 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x60 -> { // CLPL
                val bit = hl and 3
                val port = ((hl and 0x0C) ushr 2) + 4
                setIo(port, getIo(port) and (1 shl bit).inv())
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x61 -> { // TFPL
                val bit = hl and 3
                val port = ((hl and 0x0C) ushr 2) + 4
                sf = if ((getIo(port) and (1 shl bit)) == 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x62 -> { // SEPL
                val bit = hl and 3
                val port = ((hl and 0x0C) ushr 2) + 4
                setIo(port, getIo(port) or (1 shl bit))
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x63 -> executeCil()
            0x64 -> { // EXAL
                val tmp = acc
                acc = hl and 0xF
                hl = (hl and 0xF0) or tmp
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x65 -> { // LDAX
                acc = readRom(0x1000 or dp) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x66 -> { // EXAH
                val tmp = acc
                acc = (hl ushr 4) and 0xF
                hl = (hl and 0x0F) or (tmp shl 4)
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x67 -> { // LDAXI
                acc = (readRom(0x1000 or dp) ushr 4) and 0xF
                dp = (dp + 1) and 0xFFF
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                16
            }
            0x68 -> { // EXA x
                val x = readRom((pc + 1) and 0x1FFF)
                val tmp = acc
                acc = readRam(x)
                writeRam(x, tmp)
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x69 -> { // STA x
                writeRam(readRom((pc + 1) and 0x1FFF), acc)
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x6A -> { // LDA x
                acc = readRam(readRom((pc + 1) and 0x1FFF))
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x6B -> { // CMPA x
                val v = readRam(readRom((pc + 1) and 0x1FFF))
                cf = if (v >= acc) 1 else 0
                zf = if (v == acc) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            0x6C -> executeBitYB()
            0x6D -> executeBitPB()
            0x6E -> executeMathK()
            0x6F -> executeIoP()
            0x70 -> { // ADCAM
                val v = readRam(hl)
                val prevCf = cf
                acc = (acc + v + prevCf) and 0xF
                cf = if (acc < v + prevCf) 1 else 0
                zf = if (acc == 0) 1 else 0
                sf = 1 - cf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x71 -> { // ADDAM
                val v = readRam(hl)
                acc = (acc + v) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = if (acc >= v) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x72 -> { // SBCAM
                val v = readRam(hl)
                val borrow = if (cf == 0) 1 else 0
                acc = (v - acc - borrow) and 0xF
                cf = if (v >= acc + borrow) 1 else 0
                zf = if (acc == 0) 1 else 0
                sf = cf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x73 -> { // CMPAM
                val v = readRam(hl)
                cf = if (v >= acc) 1 else 0
                zf = if (v == acc) 1 else 0
                sf = 1 - zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x74 -> { // TLA
                acc = hl and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x75 -> { // EXAE
                val tmp = acc
                acc = imask
                imask = tmp
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x76 -> { // THA
                acc = (hl ushr 4) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x78 -> { // ORAM
                acc = (acc or readRam(hl)) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x79 -> { // XORAM
                acc = (acc xor readRam(hl)) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x7B -> { // ANDAM
                acc = acc and readRam(hl)
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x7C -> { // DECL
                hl = (hl and 0xF0) or ((hl - 1) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr != 15) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x7D -> { // STAMD
                writeRam(hl, acc)
                hl = (hl and 0xF0) or ((hl - 1) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr != 15) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x7E -> { // INCL
                hl = (hl and 0xF0) or ((hl + 1) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr != 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            0x7F -> { // STAMI
                writeRam(hl, acc)
                hl = (hl and 0xF0) or ((hl + 1) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr != 0) 1 else 0
                pc = (pc + 1) and 0x1FFF
                8
            }
            else -> { // DUMMY (0x54, 0x77, 0x7A)
                pc = (pc + 1) and 0x1FFF
                8
            }
        }
    }

    private fun executeCil(): Int {
        val op2 = readRom((pc + 1) and 0x1FFF)
        val r = op2 and 0x3F
        return when ((op2 ushr 6) and 3) {
            1 -> { // EICIL r
                il = il and r
                ei = 1
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            2 -> { // DICIL r
                il = il and r
                ei = 0
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            3 -> { // CIL r
                il = il and r
                sf = 1
                pc = (pc + 2) and 0x1FFF
                16
            }
            else -> {
                pc = (pc + 1) and 0x1FFF
                8
            }
        }
    }

    private fun executeBitYB(): Int {
        val by = readRom((pc + 1) and 0x1FFF)
        val b = (by ushr 4) and 3
        val y = by and 0xF
        val bitMask = 1 shl b
        when ((by ushr 6) and 3) {
            0 -> sf = if (((ram[y].toInt() and 0xF) and bitMask) == 0) 1 else 0 // TF y, b
            1 -> { // SET y, b
                ram[y] = (((ram[y].toInt() and 0xF) or bitMask) and 0xF).toByte()
                sf = 1
            }
            2 -> sf = if (((ram[y].toInt() and 0xF) and bitMask) != 0) 1 else 0 // TT y, b
            3 -> { // CLR y, b
                ram[y] = ((ram[y].toInt() and 0xF) and bitMask.inv()).toByte()
                sf = 1
            }
        }
        pc = (pc + 2) and 0x1FFF
        return 16
    }

    private fun executeBitPB(): Int {
        val bp = readRom((pc + 1) and 0x1FFF)
        val b = (bp ushr 4) and 3
        val p = bp and 0xF
        val bitMask = 1 shl b
        when ((bp ushr 6) and 3) {
            0 -> sf = if ((getIo(p) and bitMask) == 0) 1 else 0 // TFP p, b
            1 -> { // SEP p, b
                setIo(p, getIo(p) or bitMask)
                sf = 1
            }
            2 -> sf = if ((getIo(p) and bitMask) != 0) 1 else 0 // TTP p, b
            3 -> { // CLP p, b
                setIo(p, getIo(p) and bitMask.inv())
                sf = 1
            }
        }
        pc = (pc + 2) and 0x1FFF
        return 16
    }

    private fun executeMathK(): Int {
        val op2 = readRom((pc + 1) and 0x1FFF)
        val k = op2 and 0xF
        return when ((op2 ushr 4) and 0xF) {
            1 -> { // ADDL k
                hl = (hl and 0xF0) or ((hl + k) and 0xF)
                val lr = hl and 0xF
                zf = if (lr == 0) 1 else 0
                sf = if (lr >= k) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            3 -> { // CMPL k
                val lr = hl and 0xF
                zf = if (k == lr) 1 else 0
                sf = if (k >= lr) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            4 -> { // ORA k
                acc = (acc or k) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            5 -> { // ADDA k
                acc = (acc + k) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = if (acc >= k) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            6 -> { // ANDA k
                acc = acc and k
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            7 -> { // SUBA k
                acc = (k - acc) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = if (k >= acc) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            9 -> { // ADDH k
                hl = (hl + (k shl 4)) and 0xFF
                val hr = hl ushr 4
                zf = if (hr == 0) 1 else 0
                sf = if (hr >= k) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            11 -> { // CMPH k
                val hr = hl ushr 4
                zf = if (hr == k) 1 else 0
                sf = if (k >= hr) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            12 -> { // ORM k
                val v = (readRam(hl) or k) and 0xF
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            13 -> { // ADDM k
                val v = (readRam(hl) + k) and 0xF
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = if (v >= k) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            14 -> { // ANDM k
                val v = readRam(hl) and k
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = 1 - zf
                pc = (pc + 2) and 0x1FFF
                16
            }
            15 -> { // SUBM k
                val v = (k - readRam(hl)) and 0xF
                writeRam(hl, v)
                zf = if (v == 0) 1 else 0
                sf = if (k >= v) 1 else 0
                pc = (pc + 2) and 0x1FFF
                16
            }
            else -> {
                pc = (pc + 1) and 0x1FFF
                8
            }
        }
    }

    private fun executeIoP(): Int {
        val op2 = readRom((pc + 1) and 0x1FFF)
        when ((op2 ushr 6) and 3) {
            0 -> { // OUTA p
                setIo(op2 and 0x1F, acc)
                sf = 1
            }
            1 -> { // INA p
                acc = getIo(op2 and 0xF) and 0xF
                zf = if (acc == 0) 1 else 0
                sf = 1 - zf
            }
            2 -> { // OUTM p
                setIo(op2 and 0x1F, readRam(hl))
                sf = 1
            }
            3 -> { // INM p
                writeRam(hl, getIo(op2 and 0xF))
                sf = if (readRam(hl) != 0) 1 else 0
            }
        }
        pc = (pc + 2) and 0x1FFF
        return 16
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        return if ((p27 and P27_LDC) == P27_LCD_EN) {
            ram.copyOf()
        } else {
            EMPTY_VRAM.copyOf()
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

    // --- Binary State Export / Import ("KTEM73") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(1024)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putByte(acc)
        w.putInt(pc)
        w.putByte(sp)
        w.putInt(dp)
        w.putByte(hl)

        w.putByte(ei); w.putByte(cf); w.putByte(zf); w.putByte(sf)
        w.putInt(timerA); w.putInt(timerB)
        w.putByte(il); w.putByte(imask)

        w.putInt(timerACounter); w.putInt(timerBCounter); w.putInt(timeBaseCounter)
        w.putInt(ramBank)
        w.putBool(rtiStack)

        w.putByte(p0); w.putByte(p4); w.putByte(p5); w.putByte(p6); w.putByte(p7)
        w.putByte(p8); w.putByte(p9); w.putByte(p16); w.putByte(p23); w.putByte(p24)
        w.putByte(p25); w.putByte(p27); w.putByte(p28); w.putByte(p29); w.putByte(p30)

        w.putInt(sndBasicFreqDiv); w.putInt(sndFreqDiv); w.putByte(sndMode)
        w.putLong(instrCounter)
        w.putBytes(ram)

        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nAcc = r.getByte() and 0xF
            val nPc = r.getInt() and 0x1FFF
            val nSp = r.getByte() and 0xF
            val nDp = r.getInt() and 0xFFF
            val nHl = r.getByte() and 0xFF

            val nEi = r.getByte() and 1
            val nCf = r.getByte() and 1
            val nZf = r.getByte() and 1
            val nSf = r.getByte() and 1
            val nTimerA = r.getInt() and 0xFFF
            val nTimerB = r.getInt() and 0xFFF
            val nIl = r.getByte() and 0x3F
            val nImask = r.getByte() and 0xF

            val nTimerACnt = r.getInt()
            val nTimerBCnt = r.getInt()
            val nTimeBaseCnt = r.getInt()
            val nRamBank = if (r.getInt() != 0) 256 else 0
            val nRtiStack = r.getBool()

            val nP0 = r.getByte() and 0xF
            val nP4 = r.getByte() and 0xF
            val nP5 = r.getByte() and 0xF
            val nP6 = r.getByte() and 0xF
            val nP7 = r.getByte() and 0xF
            val nP8 = r.getByte() and 0xF
            val nP9 = r.getByte() and 0xF
            val nP16 = r.getByte() and 0xF
            val nP23 = r.getByte() and 0xF
            val nP24 = r.getByte() and 0xF
            val nP25 = r.getByte() and 0xF
            val nP27 = r.getByte() and 0xF
            val nP28 = r.getByte() and 0xF
            val nP29 = r.getByte() and 0xF
            val nP30 = r.getByte() and 0xF

            val nSndBasic = r.getInt()
            val nSndFreq = r.getInt()
            val nSndMode = r.getByte() and 3
            val nInstr = r.getLong()

            val nRam = ByteArray(RAM_SIZE)
            if (!r.readBytesInto(nRam)) return false

            acc = nAcc; pc = nPc; sp = nSp; dp = nDp; hl = nHl
            ei = nEi; cf = nCf; zf = nZf; sf = nSf
            timerA = nTimerA; timerB = nTimerB; il = nIl; imask = nImask
            timerACounter = nTimerACnt; timerBCounter = nTimerBCnt; timeBaseCounter = nTimeBaseCnt
            ramBank = nRamBank; rtiStack = nRtiStack

            p0 = nP0; p4 = nP4; p5 = nP5; p6 = nP6; p7 = nP7
            p8 = nP8; p9 = nP9; p16 = nP16; p23 = nP23; p24 = nP24
            p25 = nP25; p27 = nP27; p28 = nP28; p29 = nP29; p30 = nP30

            sndBasicFreqDiv = nSndBasic; sndFreqDiv = nSndFreq; sndMode = nSndMode
            instrCounter = nInstr
            System.arraycopy(nRam, 0, ram, 0, RAM_SIZE)

            matrixInput.clearPressed()
            cycleCarry = 0L
            audioQueue.clear()
            soundUpdate()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTEM73"
        private const val STATE_VERSION = 1

        private const val RAM_SIZE = 256 + 128
        private const val STACK_OFFSET = 0xC0
        private val EMPTY_VRAM = ByteArray(RAM_SIZE)

        private const val INT0_ID = 5
        private const val TRGA_ID = 3
        private const val TRGB_ID = 2
        private const val TBI_ID = 1
        private const val INT1_ID = 0

        private val INT_ENTRYS = intArrayOf(0x00C, 0x00A, 0x008, 0x006, 0x004, 0x002)
        private val TIMER_DIV = intArrayOf(1 shl 10, 1 shl 14, 1 shl 18, 1 shl 22)
        private val TIME_BASE_DIV = intArrayOf(
            0, 0, 0, 0, 1 shl 10, 1 shl 11, 1 shl 12, 1 shl 13,
            0, 0, 0, 0, 1 shl 9, 1 shl 8, 1 shl 15, 1 shl 17
        )
        private val WARMUP_TIME = intArrayOf(1 shl 18, 1 shl 14, 1 shl 16, 8)
        private val MASK2IL = intArrayOf(
            0x20, 0x21, 0x26, 0x27, 0x28, 0x29, 0x2E, 0x2F,
            0x30, 0x31, 0x36, 0x37, 0x38, 0x39, 0x3E, 0x3F
        )

        private const val P9_RAM_BANK = 8
        private const val P16_SWWT = 3
        private const val P16_SE = 4
        private const val P27_LDC = 0xC
        private const val P27_LCD_EN = 0xC
        private const val P28_IPSA = 3
        private const val P28_TMSA = 0xC
        private const val P29_IPSB = 3
        private const val P29_TMSB = 0xC
        private const val P30_SMODE = 0x3
        private const val P30_BFREQ = 0xC

        private const val SND_MODE_DISABLE = 0
        private const val SND_MODE_TONE = 1
        private const val SND_SQUARENESS_FACTOR = 5.0
        private const val SND_CHANNEL = 0
        private const val SND_BASIC_FREQ = 240000.0

        internal const val PORT_P0 = 0
        internal const val PORT_P4 = 1
        internal const val PORT_P5 = 2
        internal const val PORT_P6 = 3
        internal const val PORT_P7 = 4
        internal const val PORT_P8 = 5
        internal const val PORT_P9 = 6
        internal const val PORT_COUNT = 7
        internal const val PORT_RES = 7

        internal fun portId(name: String): Int = when (name) {
            "P0" -> PORT_P0
            "P4" -> PORT_P4
            "P5" -> PORT_P5
            "P6" -> PORT_P6
            "P7" -> PORT_P7
            "P8" -> PORT_P8
            "P9" -> PORT_P9
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): EM73000Core {
            val pullupObj = maskOptions.optJSONObject("port_pullup")
            val wakeupObj = maskOptions.optJSONObject("port_wakeup")

            val p0Pullup = (pullupObj?.optInt("P0", 0) ?: 0) and 0xF
            val p7Pullup = (pullupObj?.optInt("P7", 0) ?: 0) and 0xF
            val p8Pullup = (pullupObj?.optInt("P8", 0xF) ?: 0xF) and 0xF

            val p0Wakeup = (wakeupObj?.optInt("P0", 0) ?: 0) and 0xF
            val p8Wakeup = (wakeupObj?.optInt("P8", 0) ?: 0) and 0xF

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

            return EM73000Core(
                rom = romBytes,
                clockHz = clockHz,
                p0Pullup = p0Pullup,
                p7Pullup = p7Pullup,
                p8Pullup = p8Pullup,
                p0Wakeup = p0Wakeup,
                p8Wakeup = p8Wakeup,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections,
                svgOutputs = svgOutputs
            )
        }
    }
}
