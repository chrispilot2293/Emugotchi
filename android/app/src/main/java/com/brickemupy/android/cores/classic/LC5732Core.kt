package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Sanyo LC5732 4-bit handheld core
 * (with LC5732sound melody/alarm synthesizer — Pocket Boy No. 2, Edla Space Rescue).
 */
class LC5732Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    soundFreqTbl: Array<DoubleArray>,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>
) : KotlinClassicCore {

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size.coerceAtLeast(1)
    private val romMask = if (rom.size > 0 && (rom.size and (rom.size - 1)) == 0) rom.size - 1 else 0

    // Timer dividers
    private val div500ms = clockHz.toDouble() / 2.0
    private val div100ms = clockHz.toDouble() / 10.0
    private val div32ms = clockHz.toDouble() / (1000.0 / 32.0)

    // Memory
    private val ram = ByteArray(RAM_SIZE)       // 4-bit nibbles (0..15)
    private val lcdram = ByteArray(LCDRAM_SIZE) // 8-bit bytes (0..255)

    // CPU registers
    private var ac = 0
    private var dp = 0
    private var edp = 0
    private var sp = 0
    private var pc = 0
    private var cf = 0
    private var stack = 0
    private var treg = 0
    private var page = 0

    // Control, flags & ports
    private var halt = 0
    private var alm = 0xFF
    private var cstf = 0
    private var hef = HEF_0_PREDIV_OVFW
    private var sts = 0
    private var ps = 0
    private var pm = 0
    private var light = 0
    private var pdf = 0
    private var backup = 0

    // Sound (LC5732sound)
    private val soundFreqTbl = Array(soundFreqTbl.size) { soundFreqTbl[it].copyOf() }
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 256)

    // Execution counters
    private var cycleCounter = 0.0
    private var instrCounter = 0L
    private var totalCycles = 0.0
    private var cycleCarry = 0L

    // Matrix input (optional)
    private val matrixInput = MatrixInputController(matrixInputs, PORT_COUNT) { port, mask, level ->
        pinHandler(port, mask, level)
    }

    init {
        internalReset()
    }

    private fun readRomByte(addr: Int): Int {
        return if (romMask != 0) {
            rom[addr and romMask].toInt() and 0xFF
        } else {
            var idx = addr % romSize
            if (idx < 0) idx += romSize
            rom[idx].toInt() and 0xFF
        }
    }

    private fun soundSetAlm(value: Int) {
        val scal = value and 0xF
        val octave = (value ushr 4) and 0x3
        if (scal != 0xF && octave != 0x3 && octave < soundFreqTbl.size && scal < soundFreqTbl[octave].size) {
            val freq = soundFreqTbl[octave][scal]
            audioQueue.emitTone(SOUND_CHANNEL, freq, SQUARENESS_FACTOR, totalCycles)
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    private fun internalReset() {
        ac = 0
        dp = 0
        edp = 0
        sp = 0
        pc = 0

        cf = 0

        stack = 0
        treg = 0
        page = 0

        halt = 0

        alm = 0xFF
        cstf = 0
        hef = HEF_0_PREDIV_OVFW
        sts = 0

        ps = 0
        pm = 0
        light = 0
        pdf = 0
        backup = 0

        ram.fill(0)
        lcdram.fill(0xFF.toByte())

        soundSetAlm(alm)
    }

    override fun reset() {
        cycleCounter = 0.0
        internalReset()
        cycleCarry = 0L
        audioQueue.clear()
    }

    // --- Ports & Inputs ---

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        val m = mask and 0xF
        when (port) {
            PORT_PS -> {
                ps = ps and m.inv()
                if (level > 0) {
                    ps = (ps or m) and 0xF
                    sts = sts or STS_SCF2_PS
                    if ((hef and HEF_2_PS) != 0) halt = 0
                }
            }
            PORT_PM -> {
                pm = pm and m.inv()
                if (level > 0) {
                    pm = (pm or m) and 0xF
                    sts = sts or STS_SCF3_PM
                    if ((hef and HEF_3_PM) != 0) halt = 0
                }
            }
            PORT_RES -> {
                if (level == 1) {
                    internalReset()
                    halt = 1
                } else {
                    halt = 0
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

    // --- Memory helpers ---

    private fun getRam(): Int {
        return if (dp < RAM_SIZE) ram[dp].toInt() and 0xF else 0
    }

    private fun setRam(value: Int) {
        if (dp < RAM_SIZE) ram[dp] = (value and 0xF).toByte()
    }

    // --- Timers & Execution ---

    private fun timersClock(execCycles: Int) {
        val ec = execCycles.toDouble()
        if ((cycleCounter % div32ms) <= ec) {
            sts = sts or STS_SCF1_PREDIV
            if ((hef and HEF_1_PREDIV) != 0) halt = 0
        }
        if (cstf != 0) {
            if ((cycleCounter % div100ms) <= ec) {
                sts = sts or STS_SCF4_CHRONO
                if ((hef and HEF_4_CHRONO) != 0) halt = 0
            }
        }
        if ((cycleCounter % div500ms) <= ec) {
            sts = sts or STS_SCF0_PREDIV_OVFW
            if ((hef and HEF_0_PREDIV_OVFW) != 0) halt = 0
        }
    }

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles - cycleCarry

        while (remaining > 0L) {
            var execCycles = MCLOCK_DIV

            if (ps == 0xF) {
                internalReset()
                ps = 0xF
            }

            if (halt == 0) {
                val opcode = readRomByte(pc)
                pc++
                execCycles = executeOpcode(opcode)
                instrCounter++
            }

            cycleCounter += execCycles.toDouble()
            timersClock(execCycles)

            totalCycles += execCycles.toDouble()
            remaining -= execCycles.toLong()
        }

        cycleCarry = -remaining
    }

    private fun executeOpcode(opcode: Int): Int {
        return when {
            opcode < 0x20 -> execute00(opcode)
            opcode < 0x30 -> { // _mvi_x: 0010XXXX
                setRam(opcode and 0xF)
                MCLOCK_DIV
            }
            opcode < 0x40 -> { // _ldi_x: 0011XXXX
                ac = opcode and 0xF
                MCLOCK_DIV
            }
            opcode < 0x80 -> executeBranch(opcode)
            opcode < 0xA0 -> executeAlu(opcode)
            opcode < 0xA8 -> { // _jsr_x: 10100XXX XXXXXXXX
                stack = (pc + 1) and 0x7FF
                pc = ((opcode and 0x7) shl 8) or readRomByte(pc)
                MCLOCKx2_DIV
            }
            opcode < 0xB0 -> executeA8(opcode)
            opcode < 0xC0 -> { // _mdpl_x: 1011XXXX
                dp = (dp and 0xF0) or (opcode and 0xF)
                MCLOCK_DIV
            }
            opcode < 0xD0 -> { // _mdph_x: 1100XXXX
                dp = (dp and 0x0F) or ((opcode and 0xF) shl 4)
                MCLOCK_DIV
            }
            opcode < 0xE0 -> { // _sic_x: 1101XXXX
                hef = (hef and 0x1) or ((opcode and 0xF) shl 1)
                MCLOCK_DIV
            }
            opcode < 0xF0 -> { // _msp_x: 1110XXXX
                sp = opcode and 0xF
                MCLOCK_DIV
            }
            else -> executeF0(opcode)
        }
    }

    private fun execute00(opcode: Int): Int {
        return when (opcode) {
            0x00 -> { halt = 1; MCLOCK_DIV } // _halt
            0x01 -> { // _taat
                val data = readRomByte(0x700 or (ac shl 4) or getRam())
                ac = (data ushr 4) and 0xF
                treg = data and 0xF
                MCLOCKx2_DIV
            }
            0x02 -> { // _twrt
                lcdram[sp and 0xF] = readRomByte(0x700 or (ac shl 4) or getRam()).toByte()
                MCLOCKx2_DIV
            }
            0x03 -> { // _tmel
                val data = readRomByte(0x700 or (ac shl 4) or getRam())
                alm = data
                soundSetAlm(data)
                MCLOCKx2_DIV
            }
            0x04 -> { cstf = 0; MCLOCK_DIV } // _csp
            0x05 -> { cstf = 1; MCLOCK_DIV } // _cst
            0x06 -> { hef = hef and HEF_0_PREDIV_OVFW.inv(); MCLOCK_DIV } // _rc5
            0x07 -> { hef = hef or HEF_0_PREDIV_OVFW; MCLOCK_DIV } // _sc5
            in 0x08..0x0F -> { // _jmp_x
                pc = ((opcode and 0x7) shl 8) or readRomByte(pc)
                MCLOCKx2_DIV
            }
            0x10 -> { // _jmp_p
                pc = (page shl 8) or (ac shl 4) or getRam()
                MCLOCK_DIV
            }
            0x11 -> { page = getRam() and 0x7; MCLOCK_DIV } // _page
            0x12 -> { setRam(treg); MCLOCK_DIV } // _mtr
            0x13 -> { pc = stack; stack = 0; MCLOCK_DIV } // _rts
            0x14 -> { setRam(((pc - 1) and 0x7FF) and 0xF); MCLOCK_DIV } // _mpcl
            0x15 -> { setRam((((pc - 1) and 0x7FF) ushr 4) and 0xF); MCLOCK_DIV } // _mpcm
            0x16 -> { setRam((((pc - 1) and 0x7FF) ushr 8) and 0xF); MCLOCK_DIV } // _mpch
            0x17 -> MCLOCK_DIV // _in (unimplemented in LC5732.py)
            0x18 -> { ac = ac ushr 1; MCLOCK_DIV } // _asr0
            0x19 -> { ac = (ac ushr 1) or 0x8; MCLOCK_DIV } // _asr1
            0x1A -> { ac = (ac shl 1) and 0xF; MCLOCK_DIV } // _asl0
            0x1B -> { ac = ((ac shl 1) and 0xF) or 0x1; MCLOCK_DIV } // _asl1
            0x1C -> { dp = (dp and 0xF0) or ac; MCLOCK_DIV } // _sdpl
            0x1D -> { dp = (dp and 0x0F) or (ac shl 4); MCLOCK_DIV } // _sdph
            0x1E -> { // _edpl
                val tmp = dp
                dp = (dp and 0xF0) or (edp and 0x0F)
                edp = (edp and 0xF0) or (tmp and 0x0F)
                MCLOCK_DIV
            }
            else -> { // 0x1F: _edph
                val tmp = dp
                dp = (dp and 0x0F) or (edp and 0xF0)
                edp = (edp and 0x0F) or (tmp and 0xF0)
                MCLOCK_DIV
            }
        }
    }

    private fun executeBranch(opcode: Int): Int {
        val cond = when ((opcode ushr 3) and 0x7) {
            0 -> ac == 0              // _baz_x
            1 -> (ac and 0x1) != 0    // _bab0_x
            2 -> ac != 0              // _banz_x
            3 -> (ac and 0x2) != 0    // _bab1_x
            4 -> cf == 0              // _bcnh_x
            5 -> (ac and 0x4) != 0    // _bab2_x
            6 -> cf != 0              // _bch_x
            else -> (ac and 0x8) != 0 // _bab3_x
        }
        return if (cond) {
            pc = ((opcode and 0x7) shl 8) or readRomByte(pc)
            MCLOCKx2_DIV
        } else {
            pc++
            MCLOCK_DIV
        }
    }

    private fun executeAlu(opcode: Int): Int {
        return when (opcode) {
            0x80 -> { val r = ac + getRam() + cf; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x81 -> { val r = ac + (getRam() xor 0xF) + cf; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x82 -> { val r = ac + getRam(); ac = r and 0xF; cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x83 -> { val r = ac + (getRam() xor 0xF) + 1; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x84 -> { ac = (ac + getRam()) and 0xF; MCLOCK_DIV }
            0x85 -> { ac = ac and getRam(); MCLOCK_DIV }
            0x86 -> { ac = ac xor getRam(); MCLOCK_DIV }
            0x87 -> { ac = ac or getRam(); MCLOCK_DIV }
            0x88 -> { val r = ac + getRam() + cf; ac = r and 0xF; setRam(ac); cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x89 -> { val r = ac + (getRam() xor 0xF) + cf; ac = r and 0xF; setRam(ac); cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x8A -> { val r = ac + getRam(); ac = r and 0xF; setRam(ac); cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x8B -> { val r = ac + (getRam() xor 0xF) + 1; ac = r and 0xF; setRam(ac); cf = if (r > 0xF) 1 else 0; MCLOCK_DIV }
            0x8C -> { ac = (ac + getRam()) and 0xF; setRam(ac); MCLOCK_DIV }
            0x8D -> { ac = ac and getRam(); setRam(ac); MCLOCK_DIV }
            0x8E -> { ac = ac xor getRam(); setRam(ac); MCLOCK_DIV }
            0x8F -> { ac = ac or getRam(); setRam(ac); MCLOCK_DIV }
            0x90 -> { val x = readRomByte(pc) and 0xF; val r = ac + x + cf; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; pc++; MCLOCKx2_DIV }
            0x91 -> { val x = readRomByte(pc) and 0xF; val r = ac + (x xor 0xF) + cf; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; pc++; MCLOCKx2_DIV }
            0x92 -> { val x = readRomByte(pc) and 0xF; val r = ac + x; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; pc++; MCLOCKx2_DIV }
            0x93 -> { val x = readRomByte(pc) and 0xF; val r = ac + (x xor 0xF) + 1; ac = r and 0xF; cf = if (r > 0xF) 1 else 0; pc++; MCLOCKx2_DIV }
            0x94 -> { val x = readRomByte(pc) and 0xF; ac = (ac + x) and 0xF; pc++; MCLOCKx2_DIV }
            0x95 -> { val x = readRomByte(pc) and 0xF; ac = ac and x; pc++; MCLOCKx2_DIV }
            0x96 -> { val x = readRomByte(pc) and 0xF; ac = ac xor x; pc++; MCLOCKx2_DIV }
            0x97 -> { val x = readRomByte(pc) and 0xF; ac = ac or x; pc++; MCLOCKx2_DIV }
            0x98 -> { ac = (getRam() + 1) and 0xF; setRam(ac); MCLOCK_DIV } // _inc
            0x99 -> { ac = (getRam() - 1) and 0xF; setRam(ac); MCLOCK_DIV } // _dec
            0x9A -> { dp = (dp and 0xF0) or ((dp + 1) and 0x0F); MCLOCK_DIV } // _idpl
            0x9B -> { dp = (dp and 0xF0) or ((dp - 1) and 0x0F); MCLOCK_DIV } // _ddpl
            0x9C -> { dp = (dp + 0x10) and 0xFF; MCLOCK_DIV } // _idph
            0x9D -> { dp = (dp - 0x10) and 0xFF; MCLOCK_DIV } // _ddph
            0x9E -> { sp = (sp + 1) and 0xF; MCLOCK_DIV } // _isp
            else -> { sp = (sp - 1) and 0xF; MCLOCK_DIV } // 0x9F: _dsp
        }
    }

    private fun executeA8(opcode: Int): Int {
        return when (opcode) {
            0xA8 -> { ac = pm; MCLOCK_DIV } // _ipm
            0xA9 -> { ac = getRam(); MCLOCK_DIV } // _lda
            0xAA -> { ac = sp; MCLOCK_DIV } // _lsp
            0xAB -> { // _lhlt
                ac = (sts ushr 1) and 0xF
                sts = sts and (STS_SCF1_PREDIV or STS_SCF2_PS or STS_SCF3_PM or STS_SCF4_CHRONO).inv()
                MCLOCK_DIV
            }
            0xAC -> { // _l500
                ac = sts and STS_SCF0_PREDIV_OVFW
                sts = sts and STS_SCF0_PREDIV_OVFW.inv()
                MCLOCK_DIV
            }
            0xAD -> { setRam(ac); MCLOCK_DIV } // _sta
            0xAE -> { sp = ac; MCLOCK_DIV } // _ssp
            else -> { ac = ps; MCLOCK_DIV } // 0xAF: _ips
        }
    }

    private fun executeF0(opcode: Int): Int {
        return when (opcode) {
            0xF0 -> { cf = 0; MCLOCK_DIV } // _rcf
            0xF1 -> { cf = 1; MCLOCK_DIV } // _scf
            0xF2 -> { light = 0; MCLOCK_DIV } // _rlgt
            0xF3 -> { light = 1; MCLOCK_DIV } // _slgt
            0xF4, 0xF5, 0xF6, 0xF7 -> { pdf = opcode and 0x3; MCLOCK_DIV } // _spdr_x
            0xF8 -> { backup = 0; MCLOCK_DIV } // _rbak
            0xF9 -> { backup = 1; MCLOCK_DIV } // _sbak
            0xFA -> { // _sas_x
                alm = readRomByte(pc)
                soundSetAlm(alm)
                pc++
                MCLOCKx2_DIV
            }
            0xFB -> { // _csec
                sts = sts and (STS_SCF0_PREDIV_OVFW or STS_SCF1_PREDIV or STS_SCF4_CHRONO).inv()
                MCLOCK_DIV
            }
            0xFC -> { // _out
                lcdram[sp and 0xF] = ((ac shl 4) or getRam()).toByte()
                MCLOCK_DIV
            }
            0xFD -> { ac = dp and 0x0F; MCLOCK_DIV } // _ldpl
            0xFE -> { ac = (dp ushr 4) and 0x0F; MCLOCK_DIV } // _ldph
            else -> MCLOCK_DIV // 0xFF: _nop
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray = lcdram.copyOf()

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

    // --- Binary State Export / Import ("KTLC57") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(256)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putByte(ac)
        w.putByte(dp)
        w.putByte(edp)
        w.putByte(sp)
        w.putInt(pc and 0x7FF)
        w.putByte(cf)
        w.putInt(stack and 0x7FF)
        w.putByte(treg)
        w.putByte(page)

        w.putByte(halt)
        w.putByte(alm)
        w.putByte(cstf)
        w.putByte(hef)
        w.putByte(sts)
        w.putByte(ps)
        w.putByte(pm)
        w.putByte(light)
        w.putByte(pdf)
        w.putByte(backup)

        w.putDouble(cycleCounter)
        w.putLong(instrCounter)
        w.putBytes(ram)
        w.putBytes(lcdram)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nAc = r.getByte() and 0xF
            val nDp = r.getByte() and 0xFF
            val nEdp = r.getByte() and 0xFF
            val nSp = r.getByte() and 0xF
            val nPc = r.getInt() and 0x7FF
            val nCf = r.getByte() and 1
            val nStack = r.getInt() and 0x7FF
            val nTreg = r.getByte() and 0xF
            val nPage = r.getByte() and 0x7

            val nHalt = r.getByte() and 1
            val nAlm = r.getByte() and 0xFF
            val nCstf = r.getByte() and 1
            val nHef = r.getByte() and 0x1F
            val nSts = r.getByte() and 0x1F
            val nPs = r.getByte() and 0xF
            val nPm = r.getByte() and 0xF
            val nLight = r.getByte() and 1
            val nPdf = r.getByte() and 0x3
            val nBackup = r.getByte() and 1

            val nCycleCnt = r.getDouble()
            val nInstr = r.getLong()
            val nRam = ByteArray(RAM_SIZE)
            val nLcdram = ByteArray(LCDRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nLcdram)) return false

            // Apply atomically
            ac = nAc; dp = nDp; edp = nEdp; sp = nSp; pc = nPc
            cf = nCf; stack = nStack; treg = nTreg; page = nPage
            halt = nHalt; alm = nAlm; cstf = nCstf; hef = nHef; sts = nSts
            ps = nPs; pm = nPm; light = nLight; pdf = nPdf; backup = nBackup

            cycleCounter = nCycleCnt
            instrCounter = nInstr
            for (i in 0 until RAM_SIZE) ram[i] = (nRam[i].toInt() and 0xF).toByte()
            System.arraycopy(nLcdram, 0, lcdram, 0, LCDRAM_SIZE)

            matrixInput.clearPressed()
            cycleCarry = 0L
            audioQueue.clear()
            soundSetAlm(alm)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTLC57"
        private const val STATE_VERSION = 1

        private const val RAM_SIZE = 48
        private const val LCDRAM_SIZE = 16

        private const val MCLOCK_DIV = 4
        private const val MCLOCKx2_DIV = MCLOCK_DIV * 2

        private const val STS_SCF0_PREDIV_OVFW = 0x01
        private const val STS_SCF1_PREDIV = 0x02
        private const val STS_SCF2_PS = 0x04
        private const val STS_SCF3_PM = 0x08
        private const val STS_SCF4_CHRONO = 0x10

        private const val HEF_0_PREDIV_OVFW = 0x01
        private const val HEF_1_PREDIV = 0x02
        private const val HEF_2_PS = 0x04
        private const val HEF_3_PM = 0x08
        private const val HEF_4_CHRONO = 0x10

        private const val SQUARENESS_FACTOR = 5.0
        private const val SOUND_CHANNEL = 0

        internal const val PORT_PS = 0
        internal const val PORT_PM = 1
        internal const val PORT_COUNT = 2
        internal const val PORT_RES = 2

        internal fun portId(name: String): Int = when (name) {
            "PS" -> PORT_PS
            "PM" -> PORT_PM
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): LC5732Core {
            val tblArr = maskOptions.optJSONArray("sound_freq_tbl")
            val soundFreqTbl = if (tblArr != null) {
                Array(tblArr.length()) { oct ->
                    val row = tblArr.optJSONArray(oct)
                    if (row != null) {
                        DoubleArray(row.length()) { note -> row.optDouble(note, 0.0) }
                    } else {
                        DoubleArray(0)
                    }
                }
            } else {
                emptyArray()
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

            return LC5732Core(
                rom = romBytes,
                clockHz = clockHz,
                soundFreqTbl = soundFreqTbl,
                directInputs = directInputs,
                matrixInputs = matrixInputs
            )
        }
    }
}
