package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate OKI MSM50XX 4-bit handheld core
 * (with MSM50XXsound synthesizer — Super Mario Bros / Zelda Nelsonic Game Watch, Formel 1).
 */
class MSM50XXCore internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    soundFreqDivTbl: DoubleArray,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>
) : KotlinClassicCore {

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size.coerceAtLeast(1)
    private val romMask = if (rom.size > 0 && (rom.size and (rom.size - 1)) == 0) rom.size - 1 else 0
    private val formatTblOffset = (romSize / 2) - 64

    // Memory
    private val ram = ByteArray(RAM_SIZE)   // 4-bit nibbles (0..15)
    private val gram = ByteArray(GRAM_SIZE) // 8-bit bytes (0..255)

    // CPU registers
    private var acc = 0
    private var pc = 0
    private var cf = 0
    private var zf = 0
    private var halt = 0

    // Timers & interrupts
    private var tc = 0
    private var int16 = 0
    private var int32 = 0
    private var intFlag = 0
    private var timerCounter32 = 0
    private var timerCounter16 = 0

    // Ports & control registers
    private var pm = 0
    private var ps = 0
    private var pk = 0
    private var ld = 0
    private var fmt = 0
    private var backup = 0
    private var page = 0
    private var areg = 0xF

    // MSM50XXsound state
    private val soundFreqDiv = soundFreqDivTbl.copyOf()
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 256)
    private val sndDiv2Period = (clockHz / 16L).toInt().coerceAtLeast(1)
    private val sndDiv1Period = (clockHz / 2L).toInt().coerceAtLeast(1)
    private var sndFreg = 0
    private var sndFreg4 = 2
    private var sndMreg = 0
    private var sndMelodyDiv1 = 0
    private var sndMelodyDiv2 = 0
    private var sndState = 0
    private var sndStopped = true

    // Execution counters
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

    private fun readRomWord(byteAddr: Int): Int {
        return if (romMask != 0) {
            val hi = rom[byteAddr and romMask].toInt() and 0xFF
            val lo = rom[(byteAddr + 1) and romMask].toInt() and 0xFF
            (hi shl 8) or lo
        } else {
            var i0 = byteAddr % romSize
            if (i0 < 0) i0 += romSize
            var i1 = (byteAddr + 1) % romSize
            if (i1 < 0) i1 += romSize
            ((rom[i0].toInt() and 0xFF) shl 8) or (rom[i1].toInt() and 0xFF)
        }
    }

    private fun internalReset() {
        acc = 0
        pc = 0

        cf = 0
        zf = 0

        halt = 0

        tc = 0
        int16 = 0
        int32 = 0
        intFlag = 0

        pm = 0
        ps = 0
        pk = 0
        ld = 0

        fmt = 0
        backup = 0
        page = 0
        areg = 0xF

        ram.fill(0)
        gram.fill(0)

        soundSetSound(0)
    }

    override fun reset() {
        timerCounter32 = 0
        timerCounter16 = 0
        sndFreg4 = 2
        sndMelodyDiv1 = 0
        sndMelodyDiv2 = 0
        sndState = 0
        sndStopped = true
        internalReset()
        cycleCarry = 0L
        audioQueue.clear()
    }

    // --- Sound (MSM50XXsound) ---

    private fun emitSoundStop() {
        if (!sndStopped) {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
            sndStopped = true
        }
    }

    private fun emitSoundTone(freq: Double) {
        audioQueue.emitTone(SOUND_CHANNEL, freq, SQUARENESS_FACTOR, totalCycles)
        sndStopped = false
    }

    private fun soundClock(execCycles: Int) {
        if (sndFreg != 0) {
            sndMelodyDiv2 -= execCycles
            if (sndMelodyDiv2 <= 0) {
                sndMelodyDiv2 += sndDiv2Period
                sndState = sndState xor 2
                sndMelodyDiv1 -= sndMelodyDiv2
                if (sndMelodyDiv1 <= 0) {
                    sndMelodyDiv1 += sndDiv1Period
                    sndState = sndState xor 1
                }
                if (sndMreg == 0 && (sndState and 0x2) == 0) {
                    emitSoundStop()
                    sndFreg = 0
                } else if (
                    (sndState and sndMreg) == sndMreg &&
                    sndFreg in soundFreqDiv.indices &&
                    soundFreqDiv[sndFreg] != 0.0
                ) {
                    emitSoundTone(clockHz.toDouble() / soundFreqDiv[sndFreg])
                } else {
                    emitSoundStop()
                }
            }
        } else {
            sndState = 0
            sndMelodyDiv2 = 0
            sndMelodyDiv1 = 0
            emitSoundStop()
        }
    }

    private fun soundSetSound(value: Int) {
        sndFreg = value and 0x3
        sndMreg = (value ushr 2) and 0x3
        if (sndFreg == 2) {
            sndFreg = sndFreg4
        }
    }

    private fun soundSetFreq(value: Int) {
        sndFreg4 = value and 0xF
    }

    // --- Ports & Inputs ---

    private fun setPm(value: Int) {
        pm = value and 0xF
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(PORT_PM, pm)
        }
    }

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        val m = mask and 0xF
        when (port) {
            PORT_PS -> {
                ps = ps and m.inv()
                if (level > 0) {
                    ps = (ps or m) and 0xF
                    halt = 0
                }
            }
            PORT_PK -> {
                pk = pk and m.inv()
                if (level > 0) {
                    pk = (pk or m) and 0xF
                    halt = 0
                }
            }
            PORT_RES -> {
                if (level >= 0) {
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

    // --- Helpers ---

    private fun getAp(opcode: Int): Int {
        val a = opcode and 0xF
        return ((page shl 4) or (if (a == 0xF) areg else a)) and 0x7F
    }

    private fun getAx(opcode: Int): Int {
        val a = opcode and 0xF
        return ((opcode and 0x70) or (if (a == 0xF) areg else a)) and 0x7F
    }

    private fun mod10(v: Int): Int {
        val r = v % 10
        return if (r < 0) r + 10 else r
    }

    // --- Execution ---

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles - cycleCarry

        while (remaining > 0L) {
            if (halt == 0) {
                val opcode = readRomWord(pc shl 1)
                pc++
                executeOpcode(opcode)
                instrCounter++
            }

            if (int16 != 0) {
                timerCounter16 -= MCLOCK_DIV
                if (timerCounter16 <= 0) {
                    timerCounter16 += 2048
                    tc = (tc + 1) and 0xF
                    if (tc == 0) intFlag = intFlag or 0x8
                    halt = 0
                }
            }

            if (int32 != 0) {
                timerCounter32 -= MCLOCK_DIV
                if (timerCounter32 <= 0) {
                    timerCounter32 += 1024
                    tc = (tc + 1) and 0xF
                    if (tc == 0) intFlag = intFlag or 0x8
                    halt = 0
                }
            }

            soundClock(MCLOCK_DIV)

            totalCycles += MCLOCK_DIV.toDouble()
            remaining -= MCLOCK_DIV.toLong()
        }

        cycleCarry = -remaining
    }

    private fun executeOpcode(opcode: Int) {
        val hi = (opcode ushr 4) and 0x3FF
        when {
            hi < 0x080 -> executeLow(hi, opcode)
            hi < 0x0C0 -> { // _dsp_digit_a0 / _dsp_digit_ap
                val isAp = (hi and 0x10) != 0
                val a = if (isAp) getAp(opcode) else (opcode and 0xF)
                val d = ((opcode ushr 5) and 0x10) or ((opcode ushr 4) and 0xF)
                gram[d] = (((ram[a].toInt() and 0xF) shl 4) or acc).toByte()
            }
            hi < 0x100 -> { // _dspf_digit_ap: 00 11HP DDDD AAAA
                val a = if ((opcode and 0x0100) != 0) getAp(opcode) else (opcode and 0xF)
                val d = ((opcode ushr 5) and 0x10) or ((opcode ushr 4) and 0xF)
                val offset = formatTblOffset + (((fmt and 0x6) shl 3) or (ram[a].toInt() and 0xF))
                var word = readRomWord(offset * 2)
                if ((fmt and 0x1) != 0) word = word ushr 7
                gram[d] = ((word shl 1) and 0xFE).toByte()
            }
            hi < 0x200 -> executeImmAlu(hi, opcode)
            hi < 0x300 -> { // _jmp_adrs: 10 0AAA AAAA AAAA
                pc = opcode and 0x7FF
            }
            hi < 0x320 -> { // _adjust_n_a0 / _adjust_n_ap
                val a = if (hi >= 0x310) getAp(opcode) else (opcode and 0xF)
                val value = ram[a].toInt() and 0xF
                val mod = (((opcode ushr 4).inv()) and 0xF) + 1
                val res = value % mod
                ram[a] = res.toByte()
                acc = res
                cf = if (value >= mod) 1 else 0
                zf = if (acc == 0) 1 else 0
            }
            else -> executeHigh320(hi, opcode)
        }
    }

    private fun executeLow(hi: Int, opcode: Int) {
        when (hi) {
            0x000 -> {} // _nop
            0x002 -> { // _ror_a0
                val a = opcode and 0xF
                val cur = ram[a].toInt() and 0xF
                val cfb = cur and 1
                val v = ((cf shl 3) or (cur ushr 1)) and 0xF
                ram[a] = v.toByte(); acc = v; cf = cfb; zf = if (acc == 0) 1 else 0
            }
            0x003 -> { // _asr_a0
                val a = opcode and 0xF
                val cur = ram[a].toInt() and 0xF
                cf = cur and 1
                val v = cur ushr 1
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x004 -> { // _add_acc_a0
                val a = opcode and 0xF
                val res = (ram[a].toInt() and 0xF) + acc
                val v = res and 0xF
                ram[a] = v.toByte(); acc = v; cf = if (res > 15) 1 else 0; zf = if (acc == 0) 1 else 0
            }
            0x005 -> { // _adc_acc_a0
                val a = opcode and 0xF
                val res = (ram[a].toInt() and 0xF) + acc + cf
                val v = res % 10
                ram[a] = v.toByte(); acc = v; cf = if (res >= 10) 1 else 0; zf = if (acc == 0) 1 else 0
            }
            0x006 -> { // _bis_acc_a0
                val a = opcode and 0xF
                val v = ((ram[a].toInt() and 0xF) or acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x007 -> { // _xor_acc_a0
                val a = opcode and 0xF
                val v = ((ram[a].toInt() and 0xF) xor acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x009 -> cf = 0 // _clc
            0x00A -> zf = 0 // _clz
            0x00B -> { cf = 0; zf = 0 } // _cla
            0x00D -> pc += (ram[opcode and 0xF].toInt() and 0xF) // _jmp_a0
            0x00E -> { // _bit_acc_a0
                val a = opcode and 0xF
                zf = if (((ram[a].toInt() and 0xF).inv() and acc) != 0) 1 else 0
            }
            0x012 -> { // _ror_ap
                val a = getAp(opcode)
                val cur = ram[a].toInt() and 0xF
                val cfb = cur and 1
                val v = ((cf shl 3) or (cur ushr 1)) and 0xF
                ram[a] = v.toByte(); acc = v; cf = cfb; zf = if (acc == 0) 1 else 0
            }
            0x013 -> { // _asr_ap
                val a = getAp(opcode)
                val cur = ram[a].toInt() and 0xF
                cf = cur and 1
                val v = cur ushr 1
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x014 -> { // _add_acc_ap
                val a = getAp(opcode)
                val res = (ram[a].toInt() and 0xF) + acc
                val v = res and 0xF
                ram[a] = v.toByte(); acc = v; cf = if (res > 15) 1 else 0; zf = if (acc == 0) 1 else 0
            }
            0x015 -> { // _adc_acc_ap
                val a = getAp(opcode)
                val res = (ram[a].toInt() and 0xF) + acc + cf
                val v = res % 10
                ram[a] = v.toByte(); acc = v; cf = if (res >= 10) 1 else 0; zf = if (acc == 0) 1 else 0
            }
            0x016 -> { // _bis_acc_ap
                val a = getAp(opcode)
                val v = ((ram[a].toInt() and 0xF) or acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x017 -> { // _xor_acc_ap
                val a = getAp(opcode)
                val v = ((ram[a].toInt() and 0xF) xor acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x01D -> pc += (ram[getAp(opcode)].toInt() and 0xF) // _jmp_ap
            0x01E -> { // _bit_acc_ap
                val a = getAp(opcode)
                zf = if (((ram[a].toInt() and 0xF).inv() and acc) != 0) 1 else 0
            }
            0x023 -> { // _asl_a0
                val a = opcode and 0xF
                val cur = ram[a].toInt() and 0xF
                cf = if (cur > 7) 1 else 0
                val v = (cur shl 1) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x024 -> { // _sub_acc_a0
                val a = opcode and 0xF
                val cur = ram[a].toInt() and 0xF
                cf = if (cur < acc) 1 else 0
                val v = (cur - acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x025 -> { // _sbc_acc_a0
                val a = opcode and 0xF
                val res = (ram[a].toInt() and 0xF) - acc - cf
                cf = if (res < 0) 1 else 0
                val v = mod10(res)
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x026 -> { // _bic_acc_a0
                val a = opcode and 0xF
                val v = (ram[a].toInt() and 0xF) and acc.inv() and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x029 -> cf = 1 // _sec
            0x02A -> zf = 1 // _sez
            0x02B -> { cf = 1; zf = 1 } // _sea
            0x02D -> pc += (ram[opcode and 0xF].toInt() and 0x7) // _jmpio_a0
            0x02E -> zf = if ((ram[opcode and 0xF].toInt() and 0xF) == acc) 1 else 0 // _cmp_acc_a0
            0x033 -> { // _asl_ap
                val a = getAp(opcode)
                val cur = ram[a].toInt() and 0xF
                cf = if (cur > 7) 1 else 0
                val v = (cur shl 1) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x034 -> { // _sub_acc_ap
                val a = getAp(opcode)
                val cur = ram[a].toInt() and 0xF
                cf = if (cur < acc) 1 else 0
                val v = (cur - acc) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x035 -> { // _sbc_acc_ap
                val a = getAp(opcode)
                val res = (ram[a].toInt() and 0xF) - acc - cf
                cf = if (res < 0) 1 else 0
                val v = mod10(res)
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            0x036 -> { // _bic_acc_ap
                val a = getAp(opcode)
                val v = (ram[a].toInt() and 0xF) and acc.inv() and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (v == 0) 1 else 0
            }
            0x03D -> pc += (ram[getAp(opcode)].toInt() and 0x7) // _jmpio_ap
            0x03E -> zf = if ((ram[getAp(opcode)].toInt() and 0xF) == acc) 1 else 0 // _cmp_acc_ap
            0x040 -> halt = 1 // _halt
            0x041 -> { // _lmp_bkp_on_off
                if ((opcode and 0x2) != 0) ld = 1
                else if ((opcode and 0x1) != 0) ld = 0
                if ((opcode and 0x8) != 0) backup = 1
                else if ((opcode and 0x4) != 0) backup = 0
            }
            0x042 -> setPm(opcode and 0xF) // _matrix_mn
            0x043 -> fmt = opcode and 0xF // _format_n
            0x044 -> int16 = if ((opcode and 0x2) != 0) 1 else 0 // _int16
            0x045 -> page = opcode and 0xF // _page_n
            0x046 -> areg = opcode and 0xF // _adrs_n
            0x048 -> tc = 0 // _rstrate
            0x04B -> int32 = if ((opcode and 0x8) != 0) 1 else 0 // _int32
            0x04C -> soundSetSound(opcode and 0xF) // _buzzer_freq_sound
            0x04D -> soundSetFreq(opcode and 0xF) // _freq_n
            0x060, 0x061 -> if (cf != 0) pc += (opcode and 0x1F) // _bcs_n
            0x064, 0x065 -> if (zf != 0) pc += (opcode and 0x1F) // _bze_n
            0x066, 0x067 -> if ((zf or cf) != 0) pc += (opcode and 0x1F) // _ble_n
            0x068, 0x069 -> if (cf == 0) pc += (opcode and 0x1F) // _bcc_n
            0x06C, 0x06D -> if (zf == 0) pc += (opcode and 0x1F) // _bnz_n
            0x06E, 0x06F -> if ((zf or cf) == 0) pc += (opcode and 0x1F) // _bgt_n
            else -> {} // _dummy
        }
    }

    private fun executeImmAlu(hi: Int, opcode: Int) {
        val isAp = (hi and 0x10) != 0
        val a = if (isAp) getAp(opcode) else (opcode and 0xF)
        val d = (opcode ushr 4) and 0xF
        val cur = ram[a].toInt() and 0xF
        when ((hi ushr 5) and 0x7) {
            0 -> { // _bis_d
                val v = (cur or d) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            1 -> { // _bic_d
                val v = cur and d.inv() and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            2 -> { // _bit_d
                zf = if ((cur.inv() and d) != 0) 1 else 0
            }
            3 -> { // _cmp_d
                zf = if (cur == d) 1 else 0
            }
            4 -> { // _add_d
                val v = (cur + d) and 0xF
                ram[a] = v.toByte(); acc = v
                cf = if (acc < d) 1 else 0
                zf = if (acc == 0) 1 else 0
            }
            5 -> { // _sub_d
                cf = if (cur < d) 1 else 0
                val v = (cur - d) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
            6 -> { // _mov_d
                ram[a] = d.toByte(); acc = d; zf = if (d == 0) 1 else 0
            }
            else -> { // 7: _xor_d
                val v = (cur xor d) and 0xF
                ram[a] = v.toByte(); acc = v; zf = if (acc == 0) 1 else 0
            }
        }
    }

    private fun executeHigh320(hi: Int, opcode: Int) {
        when (hi) {
            0x341 -> { // _switch_a0
                val a = opcode and 0xF
                ram[a] = ps.toByte(); acc = ps; zf = if (acc == 0) 1 else 0
            }
            0x342 -> { // _kswitch_a0
                val a = opcode and 0xF
                ram[a] = pk.toByte(); acc = pk; zf = if (acc == 0) 1 else 0
            }
            0x344 -> { // _intmode_a0
                val a = opcode and 0xF
                val v = intFlag and 0xF
                ram[a] = v.toByte(); acc = v; intFlag = 0; zf = if (acc == 0) 1 else 0
            }
            0x349 -> { // _rate_a0
                val a = opcode and 0xF
                ram[a] = tc.toByte(); acc = tc; zf = if (acc == 0) 1 else 0
            }
            0x351 -> { // _switch_ap
                val a = getAp(opcode)
                ram[a] = ps.toByte(); acc = ps; zf = if (acc == 0) 1 else 0
            }
            0x352 -> { // _kswitch_ap
                val a = getAp(opcode)
                ram[a] = pk.toByte(); acc = pk; zf = if (acc == 0) 1 else 0
            }
            0x354 -> { // _intmode_ap
                val a = getAp(opcode)
                val v = intFlag and 0xF
                ram[a] = v.toByte(); acc = v; intFlag = 0; zf = if (acc == 0) 1 else 0
            }
            0x359 -> { // _rate_ap
                val a = getAp(opcode)
                ram[a] = tc.toByte(); acc = tc; zf = if (acc == 0) 1 else 0
            }
            0x362 -> setPm(ram[opcode and 0xF].toInt() and 0xF) // _matrix_a0
            0x363 -> fmt = ram[opcode and 0xF].toInt() and 0xF // _format_a0
            0x365 -> page = ram[opcode and 0xF].toInt() and 0xF // _page_a0
            0x366 -> areg = ram[opcode and 0xF].toInt() and 0xF // _adrs_a0
            0x372 -> setPm(ram[getAp(opcode)].toInt() and 0xF) // _matrix_ap
            0x373 -> fmt = ram[getAp(opcode)].toInt() and 0xF // _format_ap
            0x376 -> areg = ram[getAp(opcode)].toInt() and 0xF // _adrs_ap
            in 0x380..0x387 -> { // _chg_ax
                val a = getAx(opcode)
                val tmp = acc
                acc = ram[a].toInt() and 0xF
                ram[a] = tmp.toByte()
            }
            0x390 -> { // _chg_ap
                val a = getAp(opcode)
                val tmp = acc
                acc = ram[a].toInt() and 0xF
                ram[a] = tmp.toByte()
            }
            in 0x3C0..0x3C7 -> { // _mov_acc_ax
                ram[getAx(opcode)] = acc.toByte()
            }
            0x3D0 -> { // _mov_acc_ap
                ram[getAp(opcode)] = acc.toByte()
            }
            in 0x3E0..0x3E7 -> { // _mov_ax_acc
                acc = ram[getAx(opcode)].toInt() and 0xF
                zf = if (acc == 0) 1 else 0
            }
            0x3F0 -> { // _mov_ap_acc
                acc = ram[getAp(opcode)].toInt() and 0xF
                zf = if (acc == 0) 1 else 0
            }
            else -> {} // _dummy
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray {
        return if ((gram[15].toInt() and 1) != 0 || (gram[31].toInt() and 1) != 0) {
            FULL_GRAM.copyOf()
        } else {
            gram.copyOf()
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

    // --- Binary State Export / Import ("KTMS50") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(512)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putByte(acc)
        w.putInt(pc and 0xFFF)
        w.putByte(cf); w.putByte(zf); w.putByte(halt)

        w.putByte(tc); w.putByte(int16); w.putByte(int32); w.putByte(intFlag)
        w.putInt(timerCounter32); w.putInt(timerCounter16)

        w.putByte(pm); w.putByte(ps); w.putByte(pk); w.putByte(ld)
        w.putByte(fmt); w.putByte(backup); w.putByte(page); w.putByte(areg)

        w.putByte(sndFreg); w.putByte(sndFreg4); w.putByte(sndMreg)
        w.putInt(sndMelodyDiv1); w.putInt(sndMelodyDiv2); w.putByte(sndState)

        w.putLong(instrCounter)
        w.putBytes(ram)
        w.putBytes(gram)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nAcc = r.getByte() and 0xF
            val nPc = r.getInt() and 0xFFF
            val nCf = r.getByte() and 1
            val nZf = r.getByte() and 1
            val nHalt = r.getByte() and 1

            val nTc = r.getByte() and 0xF
            val nInt16 = r.getByte() and 1
            val nInt32 = r.getByte() and 1
            val nIntFlag = r.getByte() and 0xF
            val nTc32 = r.getInt()
            val nTc16 = r.getInt()

            val nPm = r.getByte() and 0xF
            val nPs = r.getByte() and 0xF
            val nPk = r.getByte() and 0xF
            val nLd = r.getByte() and 0xF
            val nFmt = r.getByte() and 0xF
            val nBackup = r.getByte() and 1
            val nPage = r.getByte() and 0xF
            val nAreg = r.getByte() and 0xF

            val nSndFreg = r.getByte() and 0xF
            val nSndFreg4 = r.getByte() and 0xF
            val nSndMreg = r.getByte() and 0x3
            val nSndDiv1 = r.getInt()
            val nSndDiv2 = r.getInt()
            val nSndState = r.getByte() and 0x3

            val nInstr = r.getLong()
            val nRam = ByteArray(RAM_SIZE)
            val nGram = ByteArray(GRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nGram)) return false

            // Apply atomically
            acc = nAcc; pc = nPc; cf = nCf; zf = nZf; halt = nHalt
            tc = nTc; int16 = nInt16; int32 = nInt32; intFlag = nIntFlag
            timerCounter32 = nTc32; timerCounter16 = nTc16
            pm = nPm; ps = nPs; pk = nPk; ld = nLd
            fmt = nFmt; backup = nBackup; page = nPage; areg = nAreg

            sndFreg = nSndFreg; sndFreg4 = nSndFreg4; sndMreg = nSndMreg
            sndMelodyDiv1 = nSndDiv1; sndMelodyDiv2 = nSndDiv2; sndState = nSndState
            sndStopped = true

            instrCounter = nInstr
            for (i in 0 until RAM_SIZE) ram[i] = (nRam[i].toInt() and 0xF).toByte()
            System.arraycopy(nGram, 0, gram, 0, GRAM_SIZE)

            matrixInput.clearPressed()
            cycleCarry = 0L
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTMS50"
        private const val STATE_VERSION = 1

        private const val RAM_SIZE = 128
        private const val GRAM_SIZE = 32
        private val FULL_GRAM = ByteArray(GRAM_SIZE) { 0xFF.toByte() }
        private const val MCLOCK_DIV = 4

        private const val SQUARENESS_FACTOR = 5.0
        private const val SOUND_CHANNEL = 0

        internal const val PORT_PS = 0
        internal const val PORT_PK = 1
        internal const val PORT_PM = 2
        internal const val PORT_COUNT = 3
        internal const val PORT_RES = 3

        internal fun portId(name: String): Int = when (name) {
            "PS" -> PORT_PS
            "PK" -> PORT_PK
            "PM" -> PORT_PM
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): MSM50XXCore {
            val freqArr = maskOptions.optJSONArray("sound_freq_div_tbl")
            val soundFreqDiv = if (freqArr != null) {
                DoubleArray(freqArr.length()) { i -> freqArr.optDouble(i, 0.0) }
            } else {
                doubleArrayOf(0.0, 4.0, 8.0, 16.0)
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

            return MSM50XXCore(
                rom = romBytes,
                clockHz = clockHz,
                soundFreqDivTbl = soundFreqDiv,
                directInputs = directInputs,
                matrixInputs = matrixInputs
            )
        }
    }
}
