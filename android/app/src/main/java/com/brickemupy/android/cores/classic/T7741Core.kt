package com.brickemupy.android.cores.classic

import com.brickemupy.android.cores.KotlinClassicCore
import org.json.JSONObject

/**
 * 100% pure-Kotlin (ART) opcode-accurate Toshiba T7741 4-bit handheld core
 * (with PinTogglingSound audio synthesis, matrix/direct input, and direct_connection support).
 */
class T7741Core internal constructor(
    private val rom: ByteArray,
    override val clockHz: Long,
    prescalerDiv0: Double,
    prescalerDiv1: Double,
    prescalerDiv2: Double,
    subClockHz: Double,
    comDiv: Int,
    private val soundGnd: Int,
    private val directInputs: Map<String, DirectButtonBinding>,
    matrixInputs: Map<String, MatrixButtonBinding>,
    private val directConnections: List<DirectConnectionConfig> = emptyList()
) : KotlinClassicCore {

    internal data class DirectConnectionConfig(
        val inputPort: Int,
        val inputMask: Int,
        val outputPort: Int,
        val outputMask: Int
    )

    override val isClockSyncSupported: Boolean = false

    private val romSize = rom.size.coerceAtLeast(1)
    private val romMask = if (rom.size > 0 && (rom.size and (rom.size - 1)) == 0) rom.size - 1 else 0

    // Timing dividers
    private val comDivD = comDiv.coerceAtLeast(1).toDouble()
    private val frameDivD = comDivD * COM_COUNT.toDouble()
    private val subClockDiv = (subClockHz / clockHz.coerceAtLeast(1L).toDouble()).let {
        if (it > 0.0) it else 1.0
    }
    private val pxDiv = PRESCALER_SIZE / prescalerDiv0.let { if (it > 0.0) it else 2.0 }
    private val pyDiv = PRESCALER_SIZE / prescalerDiv1.let { if (it > 0.0) it else 8.0 }
    private val pzDiv = PRESCALER_SIZE / prescalerDiv2.let { if (it > 0.0) it else 32.0 }

    // Memory (4-bit nibbles stored as 0..15)
    private val ram = ByteArray(RAM_SIZE)
    private val gram = ByteArray(GRAM_SIZE)

    // CPU registers
    private var pc = 0xF00
    private var a = 0
    private var b = 0
    private var h = 0
    private var l = 0

    // Flags (0 or 1)
    private var cf = 0
    private var nSf = 0
    private var pzf = 0
    private var pyf = 0
    private var pxf = 0

    // I/O & buzzer
    private var inp = 0
    private var outp = 0
    private var iop = 0
    private var bz = 0

    // Control & LCD state
    private var halt = 0
    private var gramOffset = 0
    private var scan = 1
    private var pchTmp = -1
    private var clcSrc = 0

    // Counters
    private var instrCounter = 0L
    private var cycleCounter = 0.0
    private var counter = 0.0
    private var totalCycles = 0.0
    private var cycleCarry = 0.0

    // Audio (PinTogglingSound)
    private val audioQueue = ClassicAudioQueue(clockHz, initialCapacity = 512)

    // Matrix input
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

    private fun setOut(port: Int, value: Int) {
        val v = value and 0xF
        when (port) {
            PORT_OUTP -> outp = v
            PORT_IOP -> iop = v
        }
        if (matrixInput.hasBindings()) {
            matrixInput.onPortChanged(port, v)
        }
        for (i in directConnections.indices) {
            val dc = directConnections[i]
            if (dc.outputPort == port) {
                pinHandler(dc.inputPort, dc.inputMask, v and dc.outputMask)
            }
        }
    }

    private fun soundToggle(halfWave1: Int, halfWave2: Int) {
        if (halfWave1 != halfWave2) {
            val amp = (if (halfWave1 > 0) 1.0 else 0.0) + (if (halfWave2 > 0) -1.0 else 0.0)
            audioQueue.emitTone(SOUND_CHANNEL, 0.0, amp, totalCycles)
        } else {
            audioQueue.emitStop(SOUND_CHANNEL, totalCycles)
        }
    }

    private fun internalReset() {
        pc = 0xF00
        a = 0
        b = 0
        h = 0
        l = 0

        cf = 0
        nSf = 0

        pzf = 0
        pyf = 0
        pxf = 0

        inp = 0
        bz = 0
        setOut(PORT_OUTP, outp)
        setOut(PORT_IOP, iop)

        halt = 0

        gramOffset = 0
        scan = 1
        pchTmp = -1

        ram.fill(0)
        gram.fill(0)

        clcSrc = 0
    }

    override fun reset() {
        internalReset()
        cycleCarry = 0.0
        audioQueue.clear()
    }

    private fun pinHandler(port: Int, mask: Int, level: Int) {
        val m = mask and 0xF
        when (port) {
            PORT_INP -> {
                inp = inp and m.inv()
                if (level > 0) inp = (inp or m) and 0xF
            }
            PORT_IOP -> {
                iop = iop and m.inv()
                if (level > 0) iop = (iop or m) and 0xF
            }
            PORT_RES -> {
                internalReset()
                halt = if (level > 0) 1 else 0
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

    override fun stepCycles(cycles: Long) {
        if (cycles <= 0L) return
        var remaining = cycles.toDouble() - cycleCarry

        while (remaining > 0.0) {
            var execCycles: Double
            if (halt == 0) {
                val opcode = readRomWord(pc shl 1)
                pc = (pc and 0xF00) or ((pc + 1) and 0xFF)
                execCycles = executeOpcode(opcode and 0x3FF)
                instrCounter++
            } else {
                execCycles = MCLOCK_DIV4.toDouble()
            }

            if (clcSrc != 0) {
                execCycles /= subClockDiv
            }

            val counts = execCycles * subClockDiv
            counter += counts
            cycleCounter += counts

            if ((counter % pzDiv) < counts) {
                pzf = 1
                if ((counter % pyDiv) < counts) {
                    pyf = 1
                    if ((counter % pxDiv) < counts) {
                        pxf = 1
                    }
                }
            }

            totalCycles += execCycles
            remaining -= execCycles
        }

        cycleCarry = -remaining
    }

    private fun executeOpcode(opcode: Int): Double {
        return when {
            opcode < 0x040 -> executeLow(opcode)
            opcode < 0x100 -> executeGroup040(opcode)
            opcode < 0x140 -> { // _sbit_m: 01 00bb hiii
                val bb = (opcode ushr 4) and 3
                if ((opcode and 8) != 0) {
                    val hl = (h shl 4) or l
                    val cur = ram[hl].toInt() and 0xF
                    if (bb == 1) {
                        val v = (cur or b) and 0xF
                        ram[hl] = v.toByte()
                        a = v
                    } else {
                        a = cur
                    }
                } else {
                    val hl = opcode and 7
                    val v = ((ram[hl].toInt() and 0xF) or (1 shl bb)) and 0xF
                    ram[hl] = v.toByte()
                    a = v
                }
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            opcode < 0x180 -> { // _rbit_m: 01 01bb hiii
                val bb = (opcode ushr 4) and 3
                if ((opcode and 8) != 0) {
                    val hl = (h shl 4) or l
                    val cur = ram[hl].toInt() and 0xF
                    if (bb == 1) {
                        val v = cur and b.inv() and 0xF
                        ram[hl] = v.toByte()
                        a = v
                    } else {
                        a = cur
                    }
                } else {
                    val hl = opcode and 7
                    val v = (ram[hl].toInt() and 0xF) and (1 shl bb).inv() and 0xF
                    ram[hl] = v.toByte()
                    a = v
                }
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            opcode < 0x1C0 -> { // _tbit_m: 01 10bb hiii
                val bb = (opcode ushr 4) and 3
                if ((opcode and 8) != 0) {
                    val hl = (h shl 4) or l
                    if (bb == 1) {
                        val m = ram[hl].toInt() and 0xF
                        nSf = if (m >= (m or b)) 1 else 0
                    } else {
                        nSf = 1
                    }
                } else {
                    nSf = ((ram[opcode and 7].toInt() and 0xF) ushr bb) and 1
                }
                MCLOCK_DIV1.toDouble()
            }
            opcode < 0x1D0 -> { // _outm_lcd_mhl: 01 1100 iiii
                var count = (l - (opcode and 0xF)) + 2
                if (count <= 0) count = 1
                for (k in 0 until count) {
                    gram[gramOffset] = ram[(h shl 4) or l]
                    gramOffset = (gramOffset + 1) % GRAM_SIZE
                    l = (l - 1) and 0xF
                }
                a = (a + 1) and 0xF
                h = a and 0x7
                l = 0xF
                val z = if (a == 0) 1 else 0
                cf = z
                nSf = z
                (MCLOCK_DIV4 + MCLOCK_DIV1 * (count - 1)).toDouble()
            }
            opcode < 0x1E0 -> { // _mov_pch_imm: 01 1101 iiii
                if (nSf == 0) {
                    pchTmp = opcode and 0xF
                }
                MCLOCK_DIV1.toDouble()
            }
            opcode < 0x1F0 -> { // _cmp_mhl_imm: 01 1110 iiii
                val res = (ram[(h shl 4) or l].toInt() and 0xF) - (opcode and 0xF)
                a = res and 0xF
                cf = if (res < 0) 1 else 0
                nSf = if (res != 0) 1 else 0
                MCLOCK_DIV4.toDouble()
            }
            opcode < 0x200 -> { // _delay_nl_imm: 01 1111 iiii
                val delay = MCLOCK_DIV1 + MCLOCK_DIV0 * (15 - l)
                l = opcode and 0xF
                nSf = 0
                delay.toDouble()
            }
            opcode < 0x300 -> executeGroup200(opcode)
            else -> { // _bs_imm: 11 iiii iiii
                if (nSf == 0) {
                    pc = if (pchTmp >= 0) {
                        (pchTmp shl 8) or (opcode and 0xFF)
                    } else {
                        (pc and 0xF00) or (opcode and 0xFF)
                    }
                }
                pchTmp = -1
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
        }
    }

    private fun executeLow(opcode: Int): Double {
        return when (opcode) {
            0x00, 0x05, 0x14, 0x17, 0x1F, 0x25, 0x2B, 0x2F, 0x34, 0x3F -> { // _nop
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x01 -> { // _mov_l_b
                l = b
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x02 -> { // _addc_a_mhl (matches Python T7741.py line 313: no + cf)
                val res = a + (ram[(h shl 4) or l].toInt() and 0xF)
                a = res and 0xF
                val ov = if (res > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV1.toDouble()
            }
            0x03 -> { // _inc_l
                val nl = l + 1
                l = nl and 0xF
                nSf = if (nl > 15) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x04 -> { // _scan_0
                scan = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x06 -> { // _ret0
                pc = ((ram[0x70].toInt() and 0xF) shl 8) or
                    ((ram[0x71].toInt() and 0xF) shl 4) or
                    (ram[0x72].toInt() and 0xF)
                l = 0
                nSf = 0
                MCLOCK_DIV4.toDouble()
            }
            0x07 -> { // _tst_px
                nSf = pxf
                pxf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x08 -> { // _tst_py
                nSf = pyf
                pyf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x09 -> { // _mov_m1l_a
                ram[0x10 or l] = a.toByte()
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x0A -> { // _rorc_mhl
                val hl = (h shl 4) or l
                val cur = ram[hl].toInt() and 0xF
                val ncf = cur and 1
                val v = ((cf shl 3) or (cur ushr 1)) and 0xF
                ram[hl] = v.toByte()
                a = v
                cf = ncf
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x0B -> { // _mov_a_m1l
                a = ram[0x10 or l].toInt() and 0xF
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x0C -> { // _incp10
                val hll = (h shl 4) or l
                l = (l + 1) and 0xF
                val hlh = (h shl 4) or l
                var mh = ram[hlh].toInt() and 0xF
                var ml = (ram[hll].toInt() and 0xF) + 1
                if (ml > 9) {
                    ml = (ml + 6) and 0xF
                    mh += 1
                    ram[hlh] = (mh and 0xF).toByte()
                }
                ram[hll] = (ml and 0xF).toByte()
                a = ram[hlh].toInt() and 0xF
                val ov = if (mh > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV4.toDouble()
            }
            0x0D -> { // _in_a_ip
                a = inp
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x0E -> { // _rolc_mhl
                val hl = (h shl 4) or l
                val cur = ram[hl].toInt() and 0xF
                val ncf = (cur ushr 3) and 1
                val v = (cf or (cur shl 1)) and 0xF
                ram[hl] = v.toByte()
                a = v
                cf = ncf
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x0F -> { // _mov_a_mhl
                a = ram[(h shl 4) or l].toInt() and 0xF
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x10 -> { // _mov_h_incb
                val nb = b + 1
                b = nb and 0xF
                h = nb and 0x7
                nSf = if (nb > 15) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x11 -> { // _mov_a_b
                a = b
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x12 -> { // _addc_a_b
                val res = a + b + cf
                a = res and 0xF
                val ov = if (res > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV1.toDouble()
            }
            0x13 -> { // _inc_b
                val nb = b + 1
                b = nb and 0xF
                nSf = if (nb > 15) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x15 -> { // _osc_ext
                clcSrc = 1
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x16, 0x1C, 0x1E, 0x2E, 0x36, 0x3C, 0x3E -> { // _nop2
                nSf = 0
                MCLOCK_DIV4.toDouble()
            }
            0x18 -> { // _wait_frame
                if (scan == 0) {
                    gram.fill(0xF.toByte())
                }
                gramOffset = 0
                nSf = 0
                val wait = frameDivD - (cycleCounter % frameDivD)
                if (wait > 0.0) wait else frameDivD
            }
            0x19 -> { // _mov_b_a
                b = a
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x1A -> { // _clearm_mhl_dec
                val count = b + 1
                for (k in 0 until count) {
                    l = (l - 1) and 0xF
                    ram[(h shl 4) or l] = 0
                }
                a = 0
                b = 15
                cf = 0
                nSf = 0
                (MCLOCK_DIV1 + MCLOCK_DIV1 * count).toDouble()
            }
            0x1B -> { // _out_bz_1
                bz = 1
                soundToggle(bz, soundGnd)
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x1D -> { // _in_a_iop
                a = iop
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x20 -> { // _mov_h_a
                h = a and 0x7
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x21 -> { // _mov_l_a
                l = a
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x22 -> { // _subc_a_mhl
                val res = (ram[(h shl 4) or l].toInt() and 0xF) - a - cf
                a = res and 0xF
                val br = if (res < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV1.toDouble()
            }
            0x23 -> { // _dec_l
                val nl = l - 1
                l = nl and 0xF
                nSf = if (nl < 0) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x24 -> { // _scan_1
                scan = 1
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x26 -> { // _ret1
                pc = ((ram[0x73].toInt() and 0xF) shl 8) or
                    ((ram[0x74].toInt() and 0xF) shl 4) or
                    (ram[0x75].toInt() and 0xF)
                l = 0
                nSf = 0
                MCLOCK_DIV4.toDouble()
            }
            0x27 -> { // _0027
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x28 -> { // _tst_pz
                nSf = pzf
                pzf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x29 -> { // _mov_mhl_a
                ram[(h shl 4) or l] = a.toByte()
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x2A -> { // _exe_cf_a
                val addr = ((pc and 0xFE0) or ((cf shl 4) or a)) shl 1
                val op1 = readRomWord(pc shl 1)
                var cyc = executeOpcode(op1 and 0x3FF)
                pc = (pc and 0xF00) or ((pc + 1) and 0xFF)
                val op2 = readRomWord(addr)
                cyc += executeOpcode(op2 and 0x3FF)
                cyc + MCLOCK_DIV4.toDouble()
            }
            0x2C -> { // _decp10
                val hl = (h shl 4) or l
                l = (l + 1) and 0xF
                val hl1 = (h shl 4) or l
                var mh = ram[hl1].toInt() and 0xF
                var ml = ((ram[hl].toInt() and 0xF) - 1) and 0xF
                if (ml > 9) {
                    ml = (ml + 10) and 0xF
                    mh -= 1
                    ram[hl1] = (mh and 0xF).toByte()
                }
                ram[hl] = ml.toByte()
                a = ram[hl1].toInt() and 0xF
                val br = if (mh < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV4.toDouble()
            }
            0x2D -> { // _inc_mhl
                val hl = (h shl 4) or l
                val res = (ram[hl].toInt() and 0xF) + 1
                val v = res and 0xF
                ram[hl] = v.toByte()
                a = v
                val ov = if (res > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV1.toDouble()
            }
            0x30 -> { // _mov_h_dec_b
                val res = b - 1
                b = res and 0xF
                h = res and 0x7
                nSf = if (res < 0) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x31 -> { // _mov_a_l
                a = l
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x32 -> { // _subc_a_b
                val res = b - a - cf
                a = res and 0xF
                val br = if (res < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV1.toDouble()
            }
            0x33 -> { // _dec_b
                val nb = b - 1
                b = nb and 0xF
                nSf = if (nb < 0) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x35 -> { // _osc_int
                clcSrc = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x37 -> { // _0037
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x38 -> { // _wait_com
                gramOffset = (gramOffset + SEG_COUNT / 4) % GRAM_SIZE
                nSf = 0
                val wait = comDivD - (cycleCounter % comDivD)
                if (wait > 0.0) wait else comDivD
            }
            0x39 -> { // _mov_b_l
                b = l
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x3A -> { // _clearm_mhl_inc
                val count = b + 1
                for (k in 0 until count) {
                    l = (l + 1) and 0xF
                    ram[(h shl 4) or l] = 0
                }
                a = 0
                b = 15
                cf = 0
                nSf = 0
                (MCLOCK_DIV1 + MCLOCK_DIV1 * count).toDouble()
            }
            0x3B -> { // _out_bz_0
                bz = 0
                soundToggle(bz, soundGnd)
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            else -> { // 0x3D: _dec_mhl
                val hl = (h shl 4) or l
                val res = (ram[hl].toInt() and 0xF) - 1
                val v = res and 0xF
                ram[hl] = v.toByte()
                a = v
                val br = if (res < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV1.toDouble()
            }
        }
    }

    private fun executeGroup040(opcode: Int): Double {
        val imm = opcode and 0xF
        return when (opcode ushr 4) {
            0x04 -> { // _addc_a_imm
                val res = a + imm + cf
                a = res and 0xF
                val ov = if (res > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV1.toDouble()
            }
            0x05 -> { // _subc_a_imm
                val res = imm - a - cf
                a = res and 0xF
                val br = if (res < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV1.toDouble()
            }
            0x06 -> { // _mov_mhlinc_imm
                ram[(h shl 4) or l] = imm.toByte()
                val nl = l + 1
                l = nl and 0xF
                nSf = if (nl > 15) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x07 -> { // _mov_mhl_imm
                ram[(h shl 4) or l] = imm.toByte()
                val nb = b + 1
                b = nb and 0xF
                h = nb and 0x7
                nSf = if (nb > 15) 1 else 0
                MCLOCK_DIV1.toDouble()
            }
            0x08 -> { // _movm_mhlsubi_mhl
                val count = 16 - b
                for (k in 0 until count) {
                    ram[(h shl 4) or ((l - imm) and 0xF)] = ram[(h shl 4) or l]
                    l = (l + 1) and 0xF
                }
                b = (imm - 1) and 0xF
                cf = 0
                nSf = if (imm == 0) 1 else 0
                (MCLOCK_DIV3 * (count - 1) + MCLOCK_DIV4).toDouble()
            }
            0x09 -> { // _movm_mhladdi_mhl
                val count = 16 - b
                for (k in 0 until count) {
                    ram[(h shl 4) or ((l + imm) and 0xF)] = ram[(h shl 4) or l]
                    l = (l - 1) and 0xF
                }
                b = (imm - 1) and 0xF
                cf = 0
                nSf = if (imm == 0) 1 else 0
                (MCLOCK_DIV3 * (count - 1) + MCLOCK_DIV4).toDouble()
            }
            0x0A -> { // _inc_m1i
                val hl = 0x10 or imm
                val res = (ram[hl].toInt() and 0xF) + 1
                val v = res and 0xF
                ram[hl] = v.toByte()
                a = v
                val ov = if (res > 15) 1 else 0
                cf = ov
                nSf = ov
                MCLOCK_DIV1.toDouble()
            }
            0x0B -> { // _dec_m1i
                val hl = 0x10 or imm
                val res = (ram[hl].toInt() and 0xF) - 1
                val v = res and 0xF
                ram[hl] = v.toByte()
                a = v
                val br = if (res < 0) 1 else 0
                cf = br
                nSf = br
                MCLOCK_DIV1.toDouble()
            }
            0x0C -> { // _addc10m_mhl_mbl
                var count = 16 - imm - l + 1
                if (count <= 0) count = 1
                for (k in 0 until count) {
                    val hl = (h shl 4) or l
                    var res = (ram[hl].toInt() and 0xF) + (ram[((b and 0x7) shl 4) or l].toInt() and 0xF) + cf
                    if (res > 9) {
                        res += 6
                        cf = 1
                    } else {
                        cf = 0
                    }
                    val v = res and 0xF
                    ram[hl] = v.toByte()
                    a = v
                    l = (l + 1) and 0xF
                }
                nSf = 0
                (MCLOCK_DIV4 + MCLOCK_DIV2 * (count - 1)).toDouble()
            }
            0x0D -> { // _subc10m_mhl_mbl
                var count = 16 - imm - l + 1
                if (count <= 0) count = 1
                for (k in 0 until count) {
                    val hl = (h shl 4) or l
                    var res = (ram[hl].toInt() and 0xF) - (ram[((b and 0x7) shl 4) or l].toInt() and 0xF) - cf
                    if (res < 0 || res > 9) {
                        res += 10
                        cf = 1
                    } else {
                        cf = 0
                    }
                    val v = res and 0xF
                    ram[hl] = v.toByte()
                    a = v
                    l = (l + 1) and 0xF
                }
                nSf = 0
                (MCLOCK_DIV4 + MCLOCK_DIV2 * (count - 1)).toDouble()
            }
            0x0E -> { // _out_outp_imm
                a = imm
                setOut(PORT_OUTP, a)
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            else -> { // 0x0F: _out_iop_imm
                a = imm
                setOut(PORT_IOP, a)
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
        }
    }

    private fun executeGroup200(opcode: Int): Double {
        val imm = opcode and 0xF
        return when ((opcode ushr 4) and 0xF) {
            0x0 -> { // _mov_l_imm
                l = imm
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x1, 0x5, 0x9, 0xD -> { // _call0
                ram[0x70] = ((pc ushr 8) and 0xF).toByte()
                ram[0x71] = ((pc ushr 4) and 0xF).toByte()
                ram[0x72] = (pc and 0xF).toByte()
                pc = ((opcode and 0xC0) shl 4) or 0x1F0 or imm
                l = 0
                nSf = 0
                MCLOCK_DIV4.toDouble()
            }
            0x2 -> { // _mov_a_m0i
                a = ram[imm].toInt() and 0xF
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x3, 0x7, 0xB, 0xF -> { // _call1
                ram[0x73] = ((pc ushr 8) and 0xF).toByte()
                ram[0x74] = ((pc ushr 4) and 0xF).toByte()
                ram[0x75] = (pc and 0xF).toByte()
                pc = ((opcode and 0xC0) shl 4) or 0x3F0 or imm
                l = 0
                nSf = 0
                MCLOCK_DIV4.toDouble()
            }
            0x4 -> { // _mov_b_imm
                b = imm
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x6 -> { // _mov_m0i_a
                ram[imm] = a.toByte()
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0x8 -> { // _mov_h_imm
                h = imm and 0x7
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0xA -> { // _mov_a_m1i
                a = ram[0x10 or imm].toInt() and 0xF
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            0xC -> { // _mov_a_imm
                a = imm
                cf = 0
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
            else -> { // 0xE: _mov_m1i_a
                ram[0x10 or imm] = a.toByte()
                nSf = 0
                MCLOCK_DIV1.toDouble()
            }
        }
    }

    // --- Display & Audio ---

    override fun getVram(): ByteArray = gram.copyOf()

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

    // --- Binary State Export / Import ("KTT774") ---

    override fun exportStateBytes(): ByteArray {
        val w = StateWriter(512)
        w.putMagic(STATE_MAGIC)
        w.putByte(STATE_VERSION)

        w.putInt(pc)
        w.putByte(a); w.putByte(b); w.putByte(h); w.putByte(l)
        w.putByte(cf); w.putByte(nSf)
        w.putByte(pzf); w.putByte(pyf); w.putByte(pxf)
        w.putByte(inp); w.putByte(outp); w.putByte(iop); w.putByte(bz)
        w.putByte(halt)
        w.putInt(gramOffset)
        w.putByte(scan)
        w.putInt(pchTmp)
        w.putByte(clcSrc)

        w.putLong(instrCounter)
        w.putDouble(cycleCounter)
        w.putDouble(counter)

        w.putBytes(ram)
        w.putBytes(gram)
        return w.toByteArray()
    }

    override fun importStateBytes(stateBytes: ByteArray): Boolean {
        return try {
            val r = StateReader(stateBytes)
            if (!r.checkMagic(STATE_MAGIC)) return false
            if (r.getByte() != STATE_VERSION) return false

            val nPc = r.getInt() and 0xFFF
            val nA = r.getByte() and 0xF
            val nB = r.getByte() and 0xF
            val nH = r.getByte() and 0x7
            val nL = r.getByte() and 0xF
            val nCf = r.getByte() and 1
            val nNSf = r.getByte() and 1
            val nPzf = r.getByte() and 1
            val nPyf = r.getByte() and 1
            val nPxf = r.getByte() and 1
            val nInp = r.getByte() and 0xF
            val nOutp = r.getByte() and 0xF
            val nIop = r.getByte() and 0xF
            val nBz = r.getByte() and 0xF
            val nHalt = r.getByte() and 1
            val nGramOffset = (r.getInt() % GRAM_SIZE).let { if (it < 0) it + GRAM_SIZE else it }
            val nScan = r.getByte() and 1
            val nPchTmp = r.getInt()
            val nClcSrc = r.getByte() and 1

            val nInstr = r.getLong()
            val nCycleCnt = r.getDouble()
            val nCounter = r.getDouble()

            val nRam = ByteArray(RAM_SIZE)
            val nGram = ByteArray(GRAM_SIZE)
            if (!r.readBytesInto(nRam) || !r.readBytesInto(nGram)) return false

            // Apply atomically
            pc = nPc
            a = nA; b = nB; h = nH; l = nL
            cf = nCf; nSf = nNSf
            pzf = nPzf; pyf = nPyf; pxf = nPxf
            inp = nInp; bz = nBz
            halt = nHalt
            gramOffset = nGramOffset
            scan = nScan
            pchTmp = if (nPchTmp < 0) -1 else (nPchTmp and 0xF)
            clcSrc = nClcSrc

            instrCounter = nInstr
            cycleCounter = nCycleCnt
            counter = nCounter

            for (i in 0 until RAM_SIZE) ram[i] = (nRam[i].toInt() and 0xF).toByte()
            for (i in 0 until GRAM_SIZE) gram[i] = (nGram[i].toInt() and 0xF).toByte()

            matrixInput.clearPressed()
            setOut(PORT_OUTP, nOutp)
            setOut(PORT_IOP, nIop)
            cycleCarry = 0.0
            audioQueue.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val STATE_MAGIC = "KTT774"
        private const val STATE_VERSION = 1

        private const val PRESCALER_SIZE = 32768.0
        private const val RAM_SIZE = 128
        private const val SEG_COUNT = 36
        private const val COM_COUNT = 4
        private const val GRAM_SIZE = (SEG_COUNT / 4) * COM_COUNT

        private const val MCLOCK_DIV0 = 4
        private const val MCLOCK_DIV1 = 16
        private const val MCLOCK_DIV2 = 20
        private const val MCLOCK_DIV3 = 24
        private const val MCLOCK_DIV4 = 32

        private const val SOUND_CHANNEL = 0

        internal const val PORT_INP = 0
        internal const val PORT_OUTP = 1
        internal const val PORT_IOP = 2
        internal const val PORT_COUNT = 3
        internal const val PORT_RES = 3

        internal fun portId(name: String): Int = when (name) {
            "INP" -> PORT_INP
            "OUTP" -> PORT_OUTP
            "IOP" -> PORT_IOP
            "RES" -> PORT_RES
            else -> -1
        }

        fun fromConfig(
            clockHz: Long,
            romBytes: ByteArray,
            maskOptions: JSONObject,
            peripherals: JSONObject
        ): T7741Core {
            val prescalerArr = maskOptions.optJSONArray("prescaler_div")
            val div0 = prescalerArr?.optDouble(0, 2.0) ?: 2.0
            val div1 = prescalerArr?.optDouble(1, 8.0) ?: 8.0
            val div2 = prescalerArr?.optDouble(2, 32.0) ?: 32.0
            val subClock = maskOptions.optDouble("sub_clock", 32768.0)
            val comDiv = maskOptions.optInt("com_div", 768).coerceAtLeast(1)
            val soundGnd = maskOptions.optInt("sound_gnd", 0)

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

            val directConnections = ArrayList<DirectConnectionConfig>()
            peripherals.optJSONObject("direct_connection")?.let { dc ->
                val inObj = dc.optJSONObject("input")
                val outObj = dc.optJSONObject("output")
                if (inObj != null && outObj != null) {
                    val inPort = portId(inObj.optString("port", ""))
                    val outPort = portId(outObj.optString("port", ""))
                    if (inPort >= 0 && outPort >= 0) {
                        directConnections.add(
                            DirectConnectionConfig(
                                inputPort = inPort,
                                inputMask = inObj.optInt("mask", 0),
                                outputPort = outPort,
                                outputMask = outObj.optInt("mask", 0)
                            )
                        )
                    }
                }
            }

            return T7741Core(
                rom = romBytes,
                clockHz = clockHz,
                prescalerDiv0 = div0,
                prescalerDiv1 = div1,
                prescalerDiv2 = div2,
                subClockHz = subClock,
                comDiv = comDiv,
                soundGnd = soundGnd,
                directInputs = directInputs,
                matrixInputs = matrixInputs,
                directConnections = directConnections
            )
        }
    }
}
