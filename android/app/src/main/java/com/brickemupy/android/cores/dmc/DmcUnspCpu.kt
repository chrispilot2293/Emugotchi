package com.brickemupy.android.cores.dmc

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Dedicated GeneralPlus GPCE4 u'nSP 2.0 CPU interpreter for Digimon Color & Digimon Pendulum Color.
 *
 * Ported faithfully from TamaNest `components/dmc/unsp_glue.cpp` + `isa/unsp_*.cpp`, including:
 *  - Full u'nSP ISA 2.0 instruction set (including DIVQ, MULS, extended 16-register ops)
 *  - Cross-edition BIOS ABI translation (`collabCall` + `relocateRam`) so V1-V6, Monster Hunter,
 *    Godzilla, Xros Wars, Pendulum Color 0-9, and PenC Godzilla run cleanly on 221017A/231024A BIOSes
 *  - High-level loop accelerators (`fastWait`, `waitBlock`, `spinCollapse`, `silentService`,
 *    `hlePushPixels`, `hleFillSpan`, `hleMul32`, `hleRenderBand`, `hleBlitKey`, `drawNumbered`,
 *    `spriteNumbered`) for smooth 60 FPS execution on mobile ART at 96 MHz virtual clock
 */
class DmcUnspCpu(
    private val soc: DmcGpce4
) {
    companion object {
        const val REG_SP = 0
        const val REG_R1 = 1
        const val REG_R2 = 2
        const val REG_R3 = 3
        const val REG_R4 = 4
        const val REG_BP = 5
        const val REG_SR = 6
        const val REG_PC = 7

        const val UNSP_N = 0x0200
        const val UNSP_Z = 0x0100
        const val UNSP_S = 0x0080
        const val UNSP_C = 0x0040
        const val UNSP_N_SHIFT = 9
        const val UNSP_S_SHIFT = 7

        const val FIQ_LINE = 0
        const val IRQ0_LINE = 1
        const val IRQ1_LINE = 2
        const val IRQ2_LINE = 3
        const val IRQ3_LINE = 4
        const val IRQ4_LINE = 5
        const val IRQ5_LINE = 6
        const val IRQ6_LINE = 7
        const val IRQ7_LINE = 8
    }

    val r = IntArray(16)
    val secbank = IntArray(4)

    var enableIrq = 0
    var enableFiq = 0
    var irq = 0
    var fiq = 0
    var firMove = 1
    var sb = 0
    var aq = 0
    var fra = 0
    var bnk = 0
    var ine = 0
    var pri = 8
    var sirq = 0
    var icount = 0
    var fault = false

    // Edition / BIOS configuration (mirrors TamaNest unsp_device fields)
    var vectorbase = 0x4010
    var accelerate = true
    var pendulum = false
    var biosIsPenc = false
    var blitPc = 0
    var bandPc = 0
    var waitPc = 0
    var randomPc = 0
    var callset = 0
    var tickAddr = 0x850
    var debugIdle = 0
    var debugStatus = 0
    var debugJumper = 0
    var debugPower = 0

    private val mulsValues = IntArray(16)
    private var aluLres = 0

    fun pencByteSprites(): Boolean = pendulum && (callset == 4 || callset == 6)

    fun lpc(): Int = ((r[REG_SR] and 0x3F) shl 16) or (r[REG_PC] and 0xFFFF)

    private fun lregI(reg: Int): Int = ((r[REG_SR] shl 6) and 0x3F0000) or (r[reg] and 0xFFFF)

    fun setPcLpc(address: Int) {
        r[REG_SR] = (r[REG_SR] and 0xFFC0) or ((address ushr 16) and 0x3F)
        r[REG_PC] = address and 0xFFFF
    }

    private fun addLpc(offset: Int) {
        val newLpc = (lpc() + offset) and 0x3FFFFF
        r[REG_PC] = newLpc and 0xFFFF
        r[REG_SR] = (r[REG_SR] and 0xFFC0) or ((newLpc ushr 16) and 0x3F)
    }

    private fun read16(addr: Int): Int {
        val a = addr and 0x7FFFFF
        if (a < 0x1000) return soc.ram[a].toInt() and 0xFFFF
        return soc.read16(a)
    }

    private fun write16(addr: Int, value: Int) {
        val a = addr and 0x7FFFFF
        if (a < 0x1000) {
            soc.ram[a] = value.toShort()
        } else {
            soc.write16(a, value)
        }
    }

    fun reset() {
        r.fill(0)
        secbank.fill(0)
        r[REG_PC] = read16(vectorbase + 0x07)
        enableIrq = 0
        enableFiq = 0
        firMove = 1
        sb = 0; aq = 0; fra = 0; bnk = 0; ine = 0
        pri = 8; fiq = 0; irq = 0; sirq = 0
        icount = 0; fault = false
    }

    fun setIrq(line: Int, state: Boolean) {
        val mask = 1 shl line
        sirq = if (state) (sirq or mask) else (sirq and mask.inv())
    }

    private fun bit(x: Int, n: Int): Int = (x ushr n) and 1
    private fun getDs(): Int = (r[REG_SR] ushr 10) and 0x3F
    private fun setDs(ds: Int) {
        r[REG_SR] = (r[REG_SR] and 0x03FF) or ((ds and 0x3F) shl 10)
    }

    private fun countlOne16(v: Int): Int {
        var n = 0
        while (n < 16 && (v and (0x8000 ushr n)) != 0) n++
        return n
    }

    private fun countlZero16(v: Int): Int {
        var n = 0
        while (n < 16 && (v and (0x8000 ushr n)) == 0) n++
        return n
    }

    private fun swapSecbank() {
        var t = r[REG_R1]; r[REG_R1] = secbank[0]; secbank[0] = t
        t = r[REG_R2]; r[REG_R2] = secbank[1]; secbank[1] = t
        t = r[REG_R3]; r[REG_R3] = secbank[2]; secbank[2] = t
        t = r[REG_R4]; r[REG_R4] = secbank[3]; secbank[3] = t
    }

    private fun setFr(fr: Int) {
        aq = bit(fr, 14)
        val oldBank = bnk
        bnk = bit(fr, 13)
        if (bnk != oldBank) swapSecbank()
        fra = bit(fr, 12)
        firMove = bit(fr, 11)
        sb = (fr ushr 7) and 0xF
        enableFiq = bit(fr, 6)
        enableIrq = bit(fr, 5)
        ine = bit(fr, 4)
        pri = fr and 0xF
    }

    private fun getFr(): Int =
        (aq shl 14) or (bnk shl 13) or (fra shl 12) or (firMove shl 11) or
            (sb shl 7) or (enableFiq shl 6) or (enableIrq shl 5) or (ine shl 4) or (pri and 0xF)

    private fun updateNzsc(value: Int, r0: Int, r1: Int) {
        var sr = r[REG_SR] and (UNSP_N or UNSP_Z or UNSP_S or UNSP_C).inv()
        if (bit(value, 16) != bit(r0 xor r1, 15)) sr = sr or UNSP_S
        if (bit(value, 15) != 0) sr = sr or UNSP_N
        if ((value and 0xFFFF) == 0) sr = sr or UNSP_Z
        if (bit(value, 16) != 0) sr = sr or UNSP_C
        r[REG_SR] = sr
    }

    private fun updateNz(value: Int) {
        var sr = r[REG_SR] and (UNSP_N or UNSP_Z).inv()
        if ((value and 0x8000) != 0) sr = sr or UNSP_N
        if ((value and 0xFFFF) == 0) sr = sr or UNSP_Z
        r[REG_SR] = sr
    }

    private fun pushReg(value: Int, regIdx: Int) {
        write16(r[regIdx], value)
        r[regIdx] = (r[regIdx] - 1) and 0xFFFF
    }

    private fun popReg(regIdx: Int): Int {
        r[regIdx] = (r[regIdx] + 1) and 0xFFFF
        return read16(r[regIdx])
    }

    private fun triggerFiq() {
        if (enableFiq == 0 || fiq != 0) return
        fiq = 1
        pushReg(r[REG_PC], REG_SP)
        pushReg(r[REG_SR], REG_SP)
        r[REG_PC] = read16(vectorbase + 0x06)
        r[REG_SR] = 0
    }

    private fun triggerIrq(line: Int) {
        if ((ine == 0 && irq == 1) || pri <= line || enableIrq == 0) return
        irq = 1
        pushReg(r[REG_PC], REG_SP)
        pushReg(r[REG_SR], REG_SP)
        if (ine != 0) {
            pushReg(getFr(), REG_SP)
            pri = line
        }
        r[REG_PC] = read16(vectorbase + 0x08 + line)
        r[REG_SR] = 0
    }

    private fun checkIrqs() {
        val s = sirq
        if (s == 0) return
        var highest = -1
        for (i in 0..8) {
            if (((s ushr i) and 1) != 0) { highest = i; break }
        }
        if (highest < 0) return
        if (highest == FIQ_LINE) triggerFiq() else triggerIrq(highest - 1)
    }

    // ---- Cross-edition BIOS ABI translation & HLE acceleration (TamaNest unsp_glue.cpp) ----

    fun relocateRam(v: Int): Int {
        val x = callset == 3
        if (pendulum) {
            if (callset == 0) return v
            if (callset == 5) return if (v in 0xD21..0xD3F) v + 5 else v
            if (v in 0x85E..0x861 || v in 0xCA0..0xCDF) return v + (if (callset == 6) 0x5E else 0x68)
            if (v in 0xD21..0xD3F) return v + (if (callset == 6) 0x68 else 0x73)
            return v
        }
        if (x && v == 0xC96) return 0xD18
        if (x && v == 0xC97) return 0xD17
        if (v in 0x850..0x853) return v - 0x850 + tickAddr
        if (v in 0xD03..0xD14) return v + (if (x) 0xAD else if (callset == 2) 0x1B else 9)
        if (x && v in 0xCB4..0xCC9) return v + 0x82
        if (v in 0xC8C..0xCC9) return v + (if (x) 0x81 else if (callset == 2) 0x15 else 9) + (if (v == 0xC92) 1 else 0)
        return v
    }

    private fun paint(kind: Int, y: Int, height: Int) {
        if (y >= 96 || height > 96 - y) return
        val lcd = soc.lcd
        val ram = soc.ram
        val n = (ram[0x7B8].toInt() and 0xFFFF).coerceAtMost(36)
        for (j in 0 until n) {
            val p = 0x608 + j * 12
            if ((ram[p + 8].toInt() and 0xFFFF) != 1) continue
            val x0 = ram[p + 2].toInt()
            val y0 = ram[p + 3].toInt()
            val w = ram[p + 4].toInt() and 0xFFFF
            val h = ram[p + 5].toInt() and 0xFFFF
            val l = if (x0 < 0) 0 else x0
            val rEnd = if (x0 + w > 96) 96 else (x0 + w)
            val u = if (y0 < y) y else y0
            val vEnd = if (y0 + h > y + height) (y + height) else (y0 + h)
            if (l >= rEnd || u >= vEnd) continue
            var addr = (ram[p + 6].toInt() and 0xFFFF) or ((ram[p + 7].toInt() and 0xFFFF) shl 16)
            addr = when (kind) {
                1, 2 -> addr shl 1
                3 -> addr
                else -> (addr - 0x200000) shl 1
            }
            val flip = (ram[p + 11].toInt() and 0xFFFF) != 0
            val skip = if (flip) (w - (rEnd - x0)) else (l - x0)
            var row = (addr and 1.inv()) + 2 * ((u - y0) * w + skip)
            val isSolid = (ram[p].toInt() and 0xFFFF) == 0xFFFE
            val solidColor = ram[p + 1]
            val span = rEnd - l
            for (sy in u until vEnd) {
                val dstBase = (sy + DmcSt7735.LCD_TOP) * DmcSt7735.PANEL + l
                if (isSolid) {
                    for (k in 0 until span) lcd.fb[dstBase + k] = solidColor
                } else if (!flip) {
                    for (k in 0 until span) {
                        val px = soc.flashRead16(row + k * 2)
                        if (px != 0x07E0) lcd.fb[dstBase + k] = px.toShort()
                    }
                } else {
                    for (k in 0 until span) {
                        val px = soc.flashRead16(row + k * 2)
                        if (px != 0x07E0) lcd.fb[dstBase + (span - 1 - k)] = px.toShort()
                    }
                }
                row += w * 2
            }
        }
        lcd.pxWrites += 96 * height
        val tileStart = (y + 18) ushr 4
        val tileEnd = (y + height + 17) ushr 4
        for (tile in tileStart..tileEnd) {
            if (tile in 0 until 8) {
                lcd.dirty[tile] = (lcd.dirty[tile].toInt() or 0x3F).toByte()
            }
        }
    }

    private fun spriteNumbered(delta: Int): Boolean {
        val sp = r[REG_SP] and 0xFFFF
        val slot = read16(sp + 1)
        if (slot >= 36 || soc.spiBank != 0 || sp > 0xFFA) return false
        val ram = soc.ram
        val p = 0x608 + 12 * slot
        val count = ram[0x7B8].toInt() and 0xFFFF
        if (delta == 0x97E) {
            val id = read16(sp + 2)
            val base = blitPc - 0x97E
            if (id > read16(base + 11)) return false
            val dims = 0x200000 + read16(base + 0x5C) + id * 2
            val table = 0x80000 + id * 4
            val lo = soc.flashRead16(table)
            val hi = soc.flashRead16(table + 2)
            val offset = lo or (hi shl 16)
            if ((offset and 1) != 0 || offset >= 0x380000) return false
            val words = 0x240000 + (offset ushr 1)
            ram[p] = id.toShort()
            ram[p + 2] = read16(sp + 3).toShort()
            ram[p + 3] = read16(sp + 4).toShort()
            ram[p + 4] = read16(dims).toShort()
            ram[p + 5] = read16(dims + 1).toShort()
            ram[p + 6] = words.toShort()
            ram[p + 7] = (words ushr 16).toShort()
            ram[p + 8] = read16(sp + 5).toShort()
            if (count <= slot) ram[0x7B8] = (slot + 1).toShort()
            ram[0x7BA] = lo.toShort()
            ram[0x7BB] = hi.toShort()
        } else {
            if (slot >= count) return false
            val relative = (delta == 0x6EF)
            val curX = if (relative) (ram[p + 2].toInt() and 0xFFFF) else 0
            val curY = if (relative) (ram[p + 3].toInt() and 0xFFFF) else 0
            ram[p + 2] = (curX + read16(sp + 2)).toShort()
            ram[p + 3] = (curY + read16(sp + 3)).toShort()
        }
        ram[p + 9] = ((ram[p + 2].toInt() and 0xFFFF) + (ram[p + 4].toInt() and 0xFFFF) - 1).toShort()
        ram[p + 10] = ((ram[p + 3].toInt() and 0xFFFF) + (ram[p + 5].toInt() and 0xFFFF) - 1).toShort()
        ram[0x7B9] = 1
        return true
    }

    private fun drawNumbered(): Boolean {
        val sp = r[REG_SP] and 0xFFFF
        val y = read16(sp + 1)
        val height = read16(sp + 2)
        val ram = soc.ram
        val n = ram[0x7B8].toInt() and 0xFFFF
        val validBand = (y == 24 && height == 48) || ((y == 0 || y == 72) && height == 24)
        if (!validBand || n == 0 || n > 36 || soc.spiBank != 0) return false
        for (j in 0 until n) {
            val p = 0x608 + j * 12
            if ((ram[p + 8].toInt() and 0xFFFF) != 1 || (ram[p].toInt() and 0xFFFF) == 0xFFFE) continue
            val hi = ram[p + 7].toInt() and 0xFFFF
            val fl = ram[p + 11].toInt() and 0xFFFF
            if (hi < 0x20 || hi >= 0x40 || fl > 1) return false
        }
        paint(0, y, height)
        val lcd = soc.lcd
        System.arraycopy(lcd.fb, (y + height + 17) * 128, ram, 0x7BA, 96)
        lcd.posx = 0; lcd.posminx = 0; lcd.posmaxx = 95
        lcd.posy = y + 18; lcd.posminy = y + 18; lcd.posmaxy = y + height + 17
        lcd.command = 0x2C
        lcd.commandStep = 2 * 96 * height
        lcd.pixelLatch = ram[0x7BA + 95].toInt() and 0xFFFF
        return true
    }

    /** Returns -1 if call was handled completely in HLE, otherwise returns (possibly relocated) target PC. */
    private fun collabCall(target: Int): Int {
        var v = target
        val x = (callset == 3)
        val sp = r[REG_SP] and 0xFFFF
        if (pendulum) {
            val bytes = pencByteSprites()
            if (v == (if (bytes) 0x4F9A else 0x4E8F)) {
                paint(if (bytes) 3 else 1, read16(sp + 1), read16(sp + 2))
                return -1
            }
            if (bytes && v == 0x4E8F) return 0x49DB
            if (bytes && v >= 0x539D) v -= 0x15F
            return v and 0xFFFF
        }
        if ((!x && v == 0x4E80) || (x && v == 0x4F91)) {
            paint(callset, read16(sp + 1), read16(sp + 2))
            return -1
        }
        if (x && v == 0x4E86) return 0x49CC
        if (v < 0x4E80) {
            if (x) v -= 6
        } else if (x) {
            when {
                v == 0x582F -> v = 0x55A9
                v == 0x63B6 -> {
                    var arg = 0L
                    for (i in 0 until 4) arg = arg or ((read16(sp + i + 1).toLong() and 0xFFFFL) shl (16 * i))
                    val bits = read16(sp + 5)
                    r[REG_R1] = if (bits < 64) ((arg ushr bits) and 0xFFFFL).toInt() else 0
                    return -1
                }
                v >= 0x63EC -> v -= 0x568
                v == 0x58E2 -> v = 0x564D
                v == 0x5932 -> v = 0x5181
                v == 0x59A6 -> v = 0x51F5
                v >= 0x5DCA -> v -= 0x532
                else -> v -= 0x514
            }
        } else {
            v -= 0x3AF
        }
        return v and 0xFFFF
    }

    private fun spinCollapse(p: Int): Boolean {
        if (p == 0x5F35) {
            val passes = r[REG_R1] and 0xFFFF
            if (passes <= 1 || icount < 8) return false
            val k = minOf(icount / 8, passes - 1)
            if (k <= 0) return false
            r[REG_R1] = (passes - k) and 0xFFFF
            icount -= k * 8
            return true
        }
        if (p == 0x5251 || p == 0x5376) {
            val addr = r[REG_BP] and 0xFFFF
            val value = read16(addr)
            if (value > 0x03E7) return false
            val passes = 0x03E7 - value
            if (passes > 0 && icount >= 33) {
                val k = minOf(icount / 33, passes)
                if (k > 0) {
                    write16(addr, (value + k) and 0xFFFF)
                    icount -= k * 33
                    return true
                }
            }
        }
        return false
    }

    private fun fastWait(): Boolean {
        val ram = soc.ram
        if (ram[tickAddr].toInt() != 0 || sirq != 0 || icount < 326) return false
        val n = icount / 326
        fun u32(i: Int): Long = ((ram[i].toLong() and 0xFFFFL) or ((ram[i + 1].toLong() and 0xFFFFL) shl 16))
        var a = u32(0x602); var b = u32(0x604); var c = u32(0x606); var d = u32(0x600)
        for (k in 0 until n) {
            val t = (a xor ((a shl 11) and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            a = b; b = c; c = d
            d = (d xor (d ushr 19) xor t xor (t ushr 8)) and 0xFFFFFFFFL
        }
        fun put32(i: Int, v: Long) { ram[i] = v.toShort(); ram[i + 1] = (v ushr 16).toShort() }
        put32(0x602, a); put32(0x604, b); put32(0x606, c); put32(0x600, d)
        icount -= n * 326
        return true
    }

    private fun waitBlock(off: Int): Boolean {
        val bp = r[REG_BP] and 0xFFFF
        if (sirq != 0 || bp < 0xE00 || bp > 0xFFD || soc.spiBank != 0) return false
        val ram = soc.ram
        when (off) {
            4 -> {
                if (icount < 53) return false
                val a = (ram[0x602].toLong() and 0xFFFFL) or ((ram[0x603].toLong() and 0xFFFFL) shl 16)
                val t = (a xor ((a shl 11) and 0xFFFFFFFFL)) and 0xFFFFFFFFL
                r[REG_R2] = 0x603
                val tLo = (t and 0xFFFFL).toInt()
                val tHi = ((t ushr 16) and 0xFFFFL).toInt()
                ram[bp] = tLo.toShort(); r[REG_R3] = tLo
                ram[bp + 1] = tHi.toShort(); r[REG_R4] = tHi
                r[REG_SR] = r[REG_SR] and 0xFF
                updateNz(r[REG_R4])
                r[REG_PC] = (r[REG_PC] + 15) and 0xFFFF
                icount -= 54
                return true
            }
            0x13, 0x1D, 0x27 -> {
                if (icount < 35) return false
                val dst = when (off) { 0x13 -> 0x602; 0x1D -> 0x604; else -> 0x606 }
                val src = if (dst == 0x606) 0x600 else dst + 2
                ram[dst] = ram[src]; r[REG_R2] = ram[dst].toInt() and 0xFFFF
                ram[dst + 1] = ram[src + 1]; r[REG_R3] = ram[dst + 1].toInt() and 0xFFFF
                r[REG_R4] = dst + 1
                r[REG_SR] = r[REG_SR] and 0xFF
                r[REG_PC] = (r[REG_PC] + 10) and 0xFFFF
                icount -= 36
                return true
            }
            0x31 -> {
                if (icount < 112) return false
                val t = (ram[bp].toLong() and 0xFFFFL) or ((ram[bp + 1].toLong() and 0xFFFFL) shl 16)
                val d = (ram[0x600].toLong() and 0xFFFFL) or ((ram[0x601].toLong() and 0xFFFFL) shl 16)
                val v = (d xor (d ushr 19) xor t xor (t ushr 8)) and 0xFFFFFFFFL
                ram[bp + 2] = ((t xor (t ushr 8)) and 0xFFFFL).toShort()
                sb = (((d ushr 15) and 14L) or ((t ushr 7) and 1L)).toInt()
                ram[0x600] = v.toShort(); r[REG_R1] = (v and 0xFFFFL).toInt()
                r[REG_R2] = ((d ushr 16) and 0xFFFFL).toInt()
                ram[0x601] = (v ushr 16).toShort(); r[REG_R3] = ((v ushr 16) and 0xFFFFL).toInt()
                r[REG_R4] = 0x601
                r[REG_SR] = r[REG_SR] and 0xFF
                r[REG_PC] = (r[REG_PC] + 29) and 0xFFFF
                icount -= 113
                return true
            }
        }
        return false
    }

    private fun silentService(): Boolean {
        val sp = r[REG_SP] and 0xFFFF
        val flagIdx = if (pendulum) relocateRam(0xCA1) else if (callset != 0) relocateRam(0xC8C) else 0xC8C
        if (sirq != 0 || icount < 32 || sp < 0xE00 || sp > 0xFFF || soc.ram[flagIdx].toInt() != 0) return false
        soc.ram[sp] = r[REG_BP].toShort()
        r[REG_SP] = (sp - 3) and 0xFFFF
        r[REG_BP] = (sp - 2) and 0xFFFF
        r[REG_R4] = 0
        r[REG_SR] = UNSP_Z or UNSP_C
        r[REG_PC] = if (biosIsPenc) 0x5607 else 0x54E6
        icount -= 33
        return true
    }

    private fun hlePushPixels(): Boolean {
        val count = r[REG_R2] and 0xFFFF
        if (count == 0 || icount < 63) return false
        var src = r[REG_R1] and 0xFFFF
        var remaining = count
        var cyc = 0
        val budget = icount
        val affordable = budget / 63
        var n = minOf(remaining, affordable)
        val room = 0x1000 - src
        if (room > 0) {
            if (n > room) n = room
            if (n > 0 && soc.lcdPushPixels(soc.ram, src, n)) {
                src = (src + n) and 0xFFFF
                remaining -= n
                cyc += n * 63
            }
        }
        while (remaining > 0 && cyc + 63 <= budget) {
            val px = read16(src)
            write16(0x3092, px ushr 8)
            write16(0x3092, px)
            src = (src + 1) and 0xFFFF
            remaining--
            cyc += 63
        }
        r[REG_R1] = src
        r[REG_R2] = remaining and 0xFFFF
        icount -= cyc
        if (remaining != 0) {
            setPcLpc(if (biosIsPenc) 0x5F26 else 0x5B4A)
            return true
        }
        updateNzsc(0x10000, 1, 0xFFFE)
        setPcLpc(if (biosIsPenc) 0x5F39 else 0x5B5D)
        return true
    }

    private fun hleFillSpan(): Boolean {
        val count = r[REG_R4] and 0xFFFF
        if (count == 0 || icount < 54) return false
        val value = r[REG_R1] and 0xFFFF
        val high = value ushr 8
        var remaining = count
        var cyc = 0
        val budget = icount
        val n = minOf(remaining, budget / 54)
        if (n > 0 && soc.lcdFillPixels(value, n)) {
            remaining -= n
            cyc += n * 54
        }
        while (remaining > 0 && cyc + 54 <= budget) {
            write16(0x3092, high)
            write16(0x3092, value)
            remaining--
            cyc += 54
        }
        r[REG_R4] = remaining and 0xFFFF
        icount -= cyc
        if (remaining != 0) {
            setPcLpc(if (biosIsPenc) 0x5EFA else 0x5B1E)
            return true
        }
        r[REG_R2] = 0
        sb = (value ushr 4) and 0xF
        updateNzsc(0x10000, 1, 0xFFFE)
        setPcLpc(if (biosIsPenc) 0x5F0B else 0x5B2F)
        return true
    }

    private fun hleMul32(): Boolean {
        if (icount < 94) return false
        val sp = r[REG_SP] and 0xFFFF
        val bp = r[REG_BP] and 0xFFFF
        write16(sp, bp)
        r[REG_SP] = (sp - 1) and 0xFFFF
        val aLo = read16((sp + 3) and 0xFFFF)
        val aHi = read16((sp + 4) and 0xFFFF)
        val bLo = read16((sp + 5) and 0xFFFF)
        val bHi = read16((sp + 6) and 0xFFFF)
        val p = aLo.toLong() * bLo.toLong()
        var hi = ((p ushr 16) and 0xFFFFL).toInt()
        hi = (hi + (aLo.toShort().toInt() * bHi.toShort().toInt())) and 0xFFFF
        hi = (hi + (aHi.toShort().toInt() * bLo.toShort().toInt())) and 0xFFFF
        r[REG_R1] = (p and 0xFFFFL).toInt()
        r[REG_R2] = hi
        icount -= 94
        setPcLpc(if (biosIsPenc) 0x63DF else 0x5F9B)
        return true
    }

    private fun hleBlitKey(): Boolean {
        val bp = r[REG_BP] and 0xFFFF
        val end = read16((bp + 2) and 0xFFFF)
        var i = read16((bp + 6) and 0xFFFF)
        if (((i - end) and 0xFFFF) < 0x8000) return false
        if (icount < 139) return false
        val bias = read16((bp + 4) and 0xFFFF)
        var src = (read16((bp + 8) and 0xFFFF) shl 16) or read16((bp + 7) and 0xFFFF)
        val budget = icount
        var cyc = 0
        var pxCount = 0
        while (((i - end) and 0xFFFF) >= 0x8000 && cyc < budget) {
            val v = read16(src)
            if (v != 0x07E0) {
                val dst = (i + bias + 0x07BA) and 0xFFFF
                if (dst < 0x1000) soc.ram[dst] = v.toShort() else write16(dst, v)
            }
            src = (src + 1) and 0xFFFFFF
            i = (i + 1) and 0xFFFF
            cyc += 139
            if (++pxCount > 0x10000) return false
        }
        write16((bp + 6) and 0xFFFF, i)
        write16((bp + 7) and 0xFFFF, src and 0xFFFF)
        write16((bp + 8) and 0xFFFF, (src ushr 16) and 0xFFFF)
        icount -= cyc
        val finished = ((i - end) and 0xFFFF) < 0x8000
        setPcLpc(blitPc + (if (finished) 0x22 else 0))
        return true
    }

    private fun hleRenderBand(): Boolean {
        val bp = r[REG_BP] and 0xFFFF
        val y = read16(bp)
        val count = read16(0x07B8)
        var idx = read16((bp + 1) and 0xFFFF)
        if (idx >= count || icount < 520) return false
        val ram = soc.ram
        for (i in idx until count) {
            if (read16(0x0608 + i * 12 + 11) != 0) return false
        }
        val budget = icount
        var spent = 0
        var done = 0
        while (idx < count && spent + 520 <= budget) {
            val rec = 0x0608 + idx * 12
            val gfx = read16(rec)
            val ry0 = read16(rec + 3)
            val w = read16(rec + 4)
            val x0 = read16(rec + 2)
            val x1 = read16(rec + 9)
            val ry1 = read16(rec + 10)
            val x0s = x0.toShort().toInt()
            val x1s = x1.toShort().toInt()
            if (read16(rec + 8) == 1 && ry0 <= y && ry1 >= y && x1s >= 0 && x0s <= 0x5F) {
                var cnt: Int
                val srcSkip: Int
                val bias: Int
                if (x0s < 0) {
                    val over = -x0s
                    cnt = (w - over) and 0xFFFF
                    srcSkip = over
                    bias = 0
                } else if (x1s > 0x5F) {
                    cnt = (96 - x0) and 0xFFFF
                    srcSkip = 0
                    bias = x0
                } else {
                    cnt = w
                    srcSkip = 0
                    bias = x0
                }
                if (cnt > 0x5F) cnt = 0x60
                if (cnt != 0) {
                    val row = (y - ry0) and 0xFFFF
                    if (gfx == 0xFFFE) {
                        val v = read16(rec + 1).toShort()
                        for (i in 0 until cnt) ram[0x07BA + bias + i] = v
                    } else {
                        var src = (read16(rec + 7) shl 16) or read16(rec + 6)
                        src += w * row + srcSkip
                        for (i in 0 until cnt) {
                            val px = read16(src++)
                            if (px != 0x07E0) ram[0x07BA + bias + i] = px.toShort()
                        }
                    }
                }
            }
            spent += 520
            done++
            idx++
        }
        if (done == 0) return false
        write16((bp + 1) and 0xFFFF, idx)
        icount -= spent
        setPcLpc(bandPc)
        return true
    }

    fun executeRun(cyclesBudget: Int): Int {
        icount = cyclesBudget - 1
        while (icount >= 0 && !fault) {
            val p = lpc()
            // Native sleep poll short-circuit
            val sleepPc = if (biosIsPenc) 0x596D else 0x5312
            if (p == sleepPc && (soc.read16(0x3054) and 1) == 0 &&
                (soc.read16(0x3000) or (if (pendulum) 2 else 0)) == 0xFFFF
            ) {
                icount = -1
                break
            }
            if (accelerate && (p == waitPc || p < 0x10000 || (p - randomPc in 0 until 0x32) || p == bandPc || p == blitPc)) {
                var hit = false
                if (p == waitPc && waitPc != 0) hit = fastWait()
                else if (randomPc != 0 && (p - randomPc) in 0 until 0x32) hit = waitBlock(p - randomPc)
                else if (p == bandPc && bandPc != 0) hit = hleRenderBand()
                else if (p == blitPc && blitPc != 0) hit = hleBlitKey()
                else if (biosIsPenc) {
                    hit = when (p) {
                        0x54FC -> silentService()
                        0x5F26 -> hlePushPixels()
                        0x5EFA -> hleFillSpan()
                        0x63CF -> hleMul32()
                        0x58AC, 0x59D1 -> spinCollapse(0x5251)
                        0x6379 -> spinCollapse(0x5F35)
                        else -> false
                    }
                } else {
                    hit = when (p) {
                        0x53DB -> silentService()
                        0x5251, 0x5376, 0x5F35 -> spinCollapse(p)
                        0x5B4A -> hlePushPixels()
                        0x5B1E -> hleFillSpan()
                        0x5F8B -> hleMul32()
                        else -> false
                    }
                }
                if (hit) {
                    if (sirq != 0) checkIrqs()
                    continue
                }
            }

            val op = read16(p)
            addLpc(1)
            val before = icount
            executeOne(op)
            if (before == icount) icount -= 2
            if (op != 0x9A98 && sirq != 0) checkIrqs()
        }
        return (cyclesBudget - 1) - icount
    }

    private fun executeOne(op: Int) {
        val op0 = (op ushr 12) and 15
        val opa = (op ushr 9) and 7
        val op1 = (op ushr 6) and 7
        if (op0 == 0xF) { executeFxxxGroup(op); return }
        if (opa == 0x7 && op1 < 2) { executeJumps(op); return }
        if (op0 == 0xE) { executeExxxGroup(op); return }
        executeRemaining(op)
    }

    private fun doBasicAluOps(op0: Int, r0: Int, r1: Int, r2: Int, updateFlags: Boolean): Boolean {
        when (op0) {
            0x00 -> { aluLres = r0 + r1; if (updateFlags) updateNzsc(aluLres, r0, r1) }
            0x01 -> {
                val c = if ((r[REG_SR] and UNSP_C) != 0) 1 else 0
                aluLres = r0 + r1 + c; if (updateFlags) updateNzsc(aluLres, r0, r1)
            }
            0x02 -> {
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + 1; if (updateFlags) updateNzsc(aluLres, r0, inv1)
            }
            0x03 -> {
                val c = if ((r[REG_SR] and UNSP_C) != 0) 1 else 0
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + c; if (updateFlags) updateNzsc(aluLres, r0, inv1)
            }
            0x04 -> {
                val inv1 = r1.inv() and 0xFFFF
                aluLres = r0 + inv1 + 1; if (updateFlags) updateNzsc(aluLres, r0, inv1)
                return false
            }
            0x06 -> { aluLres = (-r1) and 0xFFFF; if (updateFlags) updateNz(aluLres) }
            0x08 -> { aluLres = r0 xor r1; if (updateFlags) updateNz(aluLres) }
            0x09 -> { aluLres = r1; if (updateFlags) updateNz(aluLres) }
            0x0A -> { aluLres = r0 or r1; if (updateFlags) updateNz(aluLres) }
            0x0B -> { aluLres = r0 and r1; if (updateFlags) updateNz(aluLres) }
            0x0C -> { aluLres = r0 and r1; if (updateFlags) updateNz(aluLres); return false }
            0x0D -> { write16(r2, r0); return false }
            else -> return false
        }
        return true
    }

    private fun executeRemaining(op: Int) {
        val op0 = (op ushr 12) and 15
        val opa = (op ushr 9) and 7
        val op1 = (op ushr 6) and 7
        val opn = (op ushr 3) and 7
        val opb = op and 7
        val lowerOp = (op1 shl 4) or op0

        if (lowerOp == 0x2D) {
            var cnt = opn; var idx = opa
            icount -= 4 + 2 * cnt
            while (cnt-- > 0) { pushReg(r[idx and 7], opb); idx-- }
            return
        }
        if (lowerOp == 0x29) {
            if (op == 0x9A98) {
                icount -= 8
                if (ine != 0) setFr(popReg(REG_SP))
                r[REG_SR] = popReg(REG_SP)
                r[REG_PC] = popReg(REG_SP)
                if (fiq != 0) fiq = 0 else if (irq != 0) irq = 0
                return
            } else {
                var cnt = opn; var idx = opa
                icount -= 4 + 2 * cnt
                while (cnt-- > 0) { idx++; r[idx and 7] = popReg(opb) }
                return
            }
        }

        var r0 = r[opa]
        var r1 = 0
        var r2 = 0

        when (op1) {
            0x00 -> {
                icount -= 6
                r2 = (r[REG_BP] + (op and 0x3F)) and 0xFFFF
                if (op0 != 0x0D) r1 = read16(r2)
            }
            0x01 -> { icount -= 2; r1 = op and 0x3F }
            0x03 -> {
                icount -= if (opa == 7) 7 else 6
                val lsbits = opn and 3
                if ((opn and 4) != 0) {
                    when (lsbits) {
                        0 -> { r2 = lregI(opb); if (op0 != 0x0D) r1 = read16(r2) }
                        1 -> {
                            r2 = lregI(opb); if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] - 1) and 0xFFFF
                            if (r[opb] == 0xFFFF) r[REG_SR] = (r[REG_SR] - 0x0400) and 0xFFFF
                        }
                        2 -> {
                            r2 = lregI(opb); if (op0 != 0x0D) r1 = read16(r2)
                            r[opb] = (r[opb] + 1) and 0xFFFF
                            if (r[opb] == 0x0000) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                        }
                        3 -> {
                            r[opb] = (r[opb] + 1) and 0xFFFF
                            if (r[opb] == 0x0000) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                            r2 = lregI(opb); if (op0 != 0x0D) r1 = read16(r2)
                        }
                    }
                } else {
                    when (lsbits) {
                        0 -> { r2 = r[opb]; if (op0 != 0x0D) r1 = read16(r2) }
                        1 -> { r2 = r[opb]; if (op0 != 0x0D) r1 = read16(r2); r[opb] = (r[opb] - 1) and 0xFFFF }
                        2 -> { r2 = r[opb]; if (op0 != 0x0D) r1 = read16(r2); r[opb] = (r[opb] + 1) and 0xFFFF }
                        3 -> { r[opb] = (r[opb] + 1) and 0xFFFF; r2 = r[opb]; if (op0 != 0x0D) r1 = read16(r2) }
                    }
                }
            }
            0x04 -> when (opn) {
                0x00 -> { icount -= if (opa == 7) 5 else 3; r1 = r[opb] }
                0x01 -> {
                    icount -= if (opa == 7) 5 else 4
                    r0 = r[opb]
                    val curLpc = lpc()
                    r1 = read16(curLpc)
                    // TamaNest R45 DMC: relocate mask ROM LOAD-immediate RAM pointers for collab editions
                    val romEnd = if (biosIsPenc) 0x6500 else 0x6000
                    if (callset != 0 && op0 == 9 && curLpc in 0x4800 until romEnd) {
                        r1 = relocateRam(r1)
                    }
                    if (callset == 3 && (curLpc == 0x5444 || curLpc == 0x5456)) {
                        r1 = (r1 + 2) and 0xFFFF
                    }
                    addLpc(1)
                }
                0x02 -> {
                    icount -= if (opa == 7) 8 else 7
                    r0 = r[opb]
                    r2 = read16(lpc())
                    addLpc(1)
                    if (op0 != 0x0D) r1 = read16(r2)
                }
                0x03 -> {
                    icount -= if (opa == 7) 8 else 7
                    r1 = r0; r0 = r[opb]
                    r2 = read16(lpc())
                    addLpc(1)
                }
                else -> {
                    icount -= if (opa == 7) 5 else 3
                    var shift = (r[opb] shl 4) or sb
                    if ((shift and 0x80000) != 0) shift = shift or 0xF00000
                    shift = shift ushr (opn - 3)
                    sb = shift and 0x0F
                    r1 = (shift ushr 4) and 0xFFFF
                }
            }
            0x05 -> {
                icount -= if (opa == 7) 5 else 3
                if ((opn and 4) != 0) {
                    val shift = ((r[opb] shl 4) or sb) ushr (opn - 3)
                    sb = shift and 0x0F
                    r1 = (shift ushr 4) and 0xFFFF
                } else {
                    val shift = ((sb shl 16) or r[opb]) shl (opn + 1)
                    sb = (shift ushr 16) and 0x0F
                    r1 = shift and 0xFFFF
                }
            }
            0x06 -> {
                icount -= if (opa == 7) 5 else 3
                var shift = (((sb shl 16) or r[opb]) shl 4) or sb
                if ((opn and 4) != 0) {
                    shift = shift ushr (opn - 3); sb = shift and 0x0F
                } else {
                    shift = shift shl (opn + 1); sb = (shift ushr 20) and 0x0F
                }
                r1 = (shift ushr 4) and 0xFFFF
            }
            0x07 -> { icount -= if (opa == 7) 6 else 5; r2 = op and 0x3F; r1 = read16(r2) }
        }

        if (doBasicAluOps(op0, r0, r1, r2, opa != 7)) {
            if (op1 == 0x04 && opn == 0x03) write16(r2, aluLres) else r[opa] = aluLres and 0xFFFF
        }
    }

    private fun executeJumps(op: Int) {
        val op0 = (op ushr 12) and 15
        val op1 = (op ushr 6) and 7
        val opimm = op and 0x3F
        val sr = r[REG_SR]
        val take = when (op0) {
            0 -> (sr and UNSP_C) == 0
            1 -> (sr and UNSP_C) != 0
            2 -> (sr and UNSP_S) == 0
            3 -> (sr and UNSP_S) != 0
            4 -> (sr and UNSP_Z) == 0
            5 -> (sr and UNSP_Z) != 0
            6 -> (sr and UNSP_N) == 0
            7 -> (sr and UNSP_N) != 0
            8 -> (sr and (UNSP_Z or UNSP_C)) != UNSP_C
            9 -> (sr and (UNSP_Z or UNSP_C)) == UNSP_C
            10 -> (sr and (UNSP_Z or UNSP_S)) != 0
            11 -> (sr and (UNSP_Z or UNSP_S)) == 0
            12 -> ((sr and UNSP_N) ushr UNSP_N_SHIFT) == ((sr and UNSP_S) ushr UNSP_S_SHIFT)
            13 -> ((sr and UNSP_N) ushr UNSP_N_SHIFT) != ((sr and UNSP_S) ushr UNSP_S_SHIFT)
            14 -> true
            else -> { fault = true; return }
        }
        if (take) { icount -= 4; addLpc(if (op1 == 0) opimm else -opimm) } else { icount -= 2 }
    }

    private fun executeExxxGroup(op: Int) {
        if ((op and 0xF1C8) == 0xE000) {
            icount -= 3
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val offset = r[op and 7] and 0xF
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(r[rd], offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> r[rd] = r[rd] or (1 shl offset)
                2 -> r[rd] = r[rd] and (1 shl offset).inv()
                3 -> r[rd] = r[rd] xor (1 shl offset)
            }
            return
        }
        if ((op and 0xF1C0) == 0xE040) {
            icount -= 3
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val offset = op and 0x000F
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(r[rd], offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> r[rd] = r[rd] or (1 shl offset)
                2 -> r[rd] = r[rd] and (1 shl offset).inv()
                3 -> r[rd] = r[rd] xor (1 shl offset)
            }
            return
        }
        if ((op and 0xF1C0) == 0xE180 || (op and 0xF1C0) == 0xE1C0 ||
            (op and 0xF1C8) == 0xE100 || (op and 0xF1C8) == 0xE140
        ) {
            icount -= 6
            val bitop = (op and 0x0030) ushr 4
            val rd = (op and 0x0E00) ushr 9
            val useImm = (op and 0x0080) != 0
            val useDs = (op and 0x0040) != 0
            val offset = if (useImm) (op and 0xF) else (r[op and 7] and 0xF)
            val addr = if (useDs) (r[rd] or (getDs() shl 16)) else r[rd]
            val orig = read16(addr)
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(orig, offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> write16(addr, orig or (1 shl offset))
                2 -> write16(addr, orig and (1 shl offset).inv())
                3 -> write16(addr, orig xor (1 shl offset))
            }
            return
        }
        if ((op and 0xF1F8) == 0xE008) {
            icount -= 12
            val lres = r[(op ushr 9) and 7].toLong() * r[op and 7].toLong()
            r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
            r[REG_R3] = (lres and 0xFFFFL).toInt()
            return
        }
        if ((op and 0xF188) == 0xE108) {
            icount -= 3
            val rd = (op and 0x0E00) ushr 9
            val shiftOp = (op and 0x0070) ushr 4
            val sh = r[op and 7] and 0x1F
            when (shiftOp) {
                0 -> r[rd] = (r[rd].toShort().toInt() shr sh) and 0xFFFF
                1 -> {
                    val res = (r[rd] shl 16) shr sh
                    r[REG_R3] = (r[REG_R3] or (res and 0xFFFF)) and 0xFFFF
                    r[REG_R4] = (res ushr 16) and 0xFFFF
                }
                2 -> r[rd] = (r[rd] shl sh) and 0xFFFF
                3 -> {
                    val res = r[rd].toLong() shl sh
                    r[REG_R3] = (res and 0xFFFFL).toInt()
                    r[REG_R4] = (r[REG_R4] or ((res ushr 16) and 0xFFFFL).toInt()) and 0xFFFF
                }
                4 -> r[rd] = (r[rd] ushr sh) and 0xFFFF
                5 -> {
                    val res = (r[rd].toLong() shl 16) ushr sh
                    r[REG_R3] = (r[REG_R3] or (res and 0xFFFFL).toInt()) and 0xFFFF
                    r[REG_R4] = ((res ushr 16) and 0xFFFFL).toInt()
                }
            }
            return
        }
        icount -= 2
    }

    private fun executeFxxx000Group(op: Int) {
        if ((op and 0xFFC0) == 0xFE00) { icount -= 2; setDs(op and 0x3F); return }
        if ((op and 0xF1F8) == 0xF020) { icount -= 2; r[op and 7] = getDs(); return }
        if ((op and 0xF1F8) == 0xF028) { icount -= 2; setDs(r[op and 7]); return }
        if ((op and 0xF1F8) == 0xF030) { icount -= 2; r[op and 7] = getFr(); return }
        if ((op and 0xF1F8) == 0xF038) { icount -= 2; setFr(r[op and 7]); return }
        val opa = (op ushr 9) and 7
        val opb = op and 7
        icount -= 12
        var lres = r[opa].toLong() * r[opb].toLong()
        if ((r[opb] and 0x8000) != 0) lres -= r[opa].toLong() shl 16
        r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
        r[REG_R3] = (lres and 0xFFFFL).toInt()
    }

    private fun executeFxxx001Group(op: Int) {
        if ((op and 0xF3C0) == 0xF040) {
            icount -= 9
            var r1 = read16(lpc())
            if (op == 0xF060 && blitPc != 0 && accelerate) {
                val delta = blitPc - (0x200000 + r1)
                if ((delta == 0x2A7 && drawNumbered()) ||
                    ((delta == 0x97E || delta == 0x7D4 || delta == 0x6EF) && spriteNumbered(delta))
                ) {
                    addLpc(1)
                    return
                }
            }
            if ((callset != 0 || pendulum) && op == 0xF040 && lpc() >= 0x200000) {
                val translated = collabCall(r1)
                if (translated < 0) {
                    addLpc(1)
                    return
                }
                r1 = translated
            }
            addLpc(1)
            pushReg(r[REG_PC], REG_SP)
            pushReg(r[REG_SR], REG_SP)
            r[REG_PC] = r1
            r[REG_SR] = (r[REG_SR] and 0xFFC0) or (op and 0x3F)
            return
        }
        if ((op and 0xF3C0) == 0xF240) {
            icount -= 7
            val bitop = (op and 0x0030) ushr 4
            val offset = op and 0x000F
            val d = (op and 0x0400) ushr 10
            val imm16 = read16(lpc())
            addLpc(1)
            val addr = if (d != 0) (imm16 or (getDs() shl 16)) else imm16
            val orig = read16(addr)
            r[REG_SR] = (r[REG_SR] and UNSP_Z.inv()) or (if (bit(orig, offset) != 0) 0 else UNSP_Z)
            when (bitop) {
                1 -> write16(addr, orig or (1 shl offset))
                2 -> write16(addr, orig and (1 shl offset).inv())
                3 -> write16(addr, orig xor (1 shl offset))
            }
            return
        }
        icount -= 2
    }

    private fun executeDivq() {
        var p = if (aq != 0) (r[REG_R4] and 0xFFFF) - 0x10000 else (r[REG_R4] and 0xFFFF)
        var q = r[REG_R3] and 0xFFFF
        val d = r[REG_R2] and 0xFFFF
        p = p * 2 + (q ushr 15)
        q = (q shl 1) and 0xFFFF
        p = if (aq != 0) p + d else p - d
        aq = if (p < 0) 1 else 0
        if (aq == 0) q = q or 1
        r[REG_R4] = p and 0xFFFF
        r[REG_R3] = q
    }

    private fun executeFxxx101Group(op: Int) {
        icount -= 1
        val low = op and 0x01FF
        when (low) {
            0x146 -> { fra = 0; return }
            0x147 -> { fra = 1; return }
            0x14A -> { if (bnk != 0) swapSecbank(); bnk = 0; return }
            0x14B -> { if (bnk == 0) swapSecbank(); bnk = 1; return }
            0x14D -> { ine = 0; return }
            0x14F -> { ine = 1; return }
            0x144 -> { firMove = 1; return }
            0x145 -> { firMove = 0; return }
            0x161, 0x169, 0x171, 0x179 -> {
                val addr = r[REG_R3] or ((r[REG_R4] and 0x3F) shl 16)
                pushReg(r[REG_PC], REG_SP)
                pushReg(r[REG_SR], REG_SP)
                r[REG_PC] = addr and 0xFFFF
                r[REG_SR] = (r[REG_SR] and 0xFFC0) or ((addr ushr 16) and 0x3F)
                return
            }
            0x163, 0x16B, 0x173, 0x17B -> { executeDivq(); return }
            0x164, 0x16C, 0x174, 0x17C -> {
                val r4 = r[REG_R4]
                r[REG_R2] = ((if ((r4 and 0x8000) != 0) countlOne16(r4) else countlZero16(r4)) - 1) and 0xFFFF
                return
            }
        }
        icount -= 2
        when (low) {
            0x140 -> { enableIrq = 0; enableFiq = 0 }
            0x141 -> { enableIrq = 1; enableFiq = 0 }
            0x142 -> { enableIrq = 0; enableFiq = 1 }
            0x143 -> { enableIrq = 1; enableFiq = 1 }
            0x148 -> enableIrq = 0
            0x149 -> enableIrq = 1
            0x14C -> enableFiq = 0
            0x14E -> enableFiq = 1
        }
    }

    private fun executeMuls(rd: Int, rs: Int, size: Int, rdSigned: Boolean) {
        icount -= 4 + size * 2
        val rdv = r[rd]; val rsv = r[rs]
        var lres = 0L
        for (i in 0 until size) {
            val v = read16((rdv + i) and 0xFFFF)
            mulsValues[i] = v
            val rhs = read16((rsv + i) and 0xFFFF).toShort().toLong()
            val a = if (rdSigned) v.toShort().toLong() else v.toLong()
            lres += a * rhs
        }
        sb = 0
        if (firMove != 0) {
            for (i in size - 1 downTo 1) write16((rdv + i) and 0xFFFF, mulsValues[i - 1])
        }
        r[rd] = (r[rd] + size) and 0xFFFF
        r[rs] = (r[rs] + size) and 0xFFFF
        r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
        r[REG_R3] = (lres and 0xFFFFL).toInt()
    }

    private fun executeFxxxGroup(op: Int) {
        when ((op and 0x01C0) ushr 6) {
            0 -> executeFxxx000Group(op)
            1 -> executeFxxx001Group(op)
            2 -> {
                if ((op and 0xFFC0) == 0xFE80) {
                    icount -= 5
                    r[REG_PC] = read16(lpc())
                    r[REG_SR] = (r[REG_SR] and 0xFFC0) or (op and 0x3F)
                } else {
                    val rawSize = (op ushr 3) and 7
                    executeMuls((op ushr 9) and 7, op and 7, if (rawSize != 0) rawSize else 16, rdSigned = false)
                }
            }
            3 -> {
                if ((op and 0xFFC0) == 0xFEC0) {
                    icount -= 5
                    r[REG_PC] = r[REG_R3]
                    r[REG_SR] = (r[REG_SR] and 0xFFC0) or (r[REG_R4] and 0x3F)
                } else {
                    executeMuls((op ushr 9) and 7, op and 7, ((op ushr 3) and 7) + 8, rdSigned = false)
                }
            }
            4 -> {
                if ((op and 0xF1F8) == 0xF108) {
                    icount -= 12
                    val lres = r[(op ushr 9) and 7].toShort().toLong() * r[op and 7].toShort().toLong()
                    r[REG_R4] = ((lres ushr 16) and 0xFFFFL).toInt()
                    r[REG_R3] = (lres and 0xFFFFL).toInt()
                } else icount -= 2
            }
            5 -> executeFxxx101Group(op)
            6 -> {
                if (op == 0xFF80) executeExtendedGroup()
                else {
                    val rawSize = (op ushr 3) and 7
                    executeMuls((op ushr 9) and 7, op and 7, if (rawSize != 0) rawSize else 16, rdSigned = true)
                }
            }
            7 -> executeMuls((op ushr 9) and 7, op and 7, ((op ushr 3) and 7) + 8, rdSigned = true)
        }
    }

    private fun executeExtendedGroup() {
        val ximm = read16(lpc())
        addLpc(1)
        when ((ximm and 0x01F0) ushr 4) {
            0x00, 0x10 -> {
                icount -= 4
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (doBasicAluOps(aluop, r[ra], r[rb], r[ra], ra != 7)) r[ra] = aluLres and 0xFFFF
            }
            0x02 -> {
                val rb = ximm and 15
                var size = (ximm and 0x7000) ushr 12
                var rx = (ximm and 0x0E00) ushr 9
                if (size == 0) size = 8
                icount -= 4 + size * 2
                if ((ximm and 0x8000) != 0) {
                    while (size-- > 0) { pushReg(r[(rx and 7) + 8], rb); rx-- }
                } else {
                    while (size-- > 0) { rx++; r[(rx and 7) + 8] = popReg(rb) }
                }
            }
            0x04, 0x14 -> {
                icount -= 5
                val imm16 = read16(lpc()); addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (doBasicAluOps(aluop, r[rb], imm16, 0, ra != 7)) r[ra] = aluLres and 0xFFFF
            }
            0x06, 0x16 -> {
                icount -= 7
                val imm16 = read16(lpc()); addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (doBasicAluOps(aluop, r[rb], read16(imm16), imm16, ra != 7)) r[ra] = aluLres and 0xFFFF
            }
            0x07, 0x17 -> {
                icount -= 7
                val imm16 = read16(lpc()); addLpc(1)
                val aluop = (ximm ushr 12) and 15
                val rb = ximm and 15
                val ra = ((ximm and 0x0E00) ushr 9) or ((ximm and 0x0100) ushr 5)
                if (doBasicAluOps(aluop, r[ra], r[rb], imm16, true)) write16(imm16, aluLres)
            }
            0x08, 0x09, 0x0A, 0x0B -> {
                icount -= 6
                val aluop = (ximm ushr 12) and 15
                val ry = (ximm and 7) + 8
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val useDs = bit(ximm, 5) != 0
                val form = (ximm and 0x0018) ushr 3
                val r0 = r[rx]; var r1 = 0; var r2 = 0
                when (form) {
                    0 -> { r2 = if (useDs) lregI(ry) else r[ry]; if (aluop != 0x0D) r1 = read16(r2) }
                    1 -> {
                        r2 = if (useDs) lregI(ry) else r[ry]; if (aluop != 0x0D) r1 = read16(r2)
                        r[ry] = (r[ry] - 1) and 0xFFFF
                        if (r[ry] == 0xFFFF && useDs) r[REG_SR] = (r[REG_SR] - 0x0400) and 0xFFFF
                    }
                    2 -> {
                        r2 = if (useDs) lregI(ry) else r[ry]; if (aluop != 0x0D) r1 = read16(r2)
                        r[ry] = (r[ry] + 1) and 0xFFFF
                        if (r[ry] == 0x0000 && useDs) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                    }
                    3 -> {
                        r[ry] = (r[ry] + 1) and 0xFFFF
                        if (r[ry] == 0x0000 && useDs) r[REG_SR] = (r[REG_SR] + 0x0400) and 0xFFFF
                        r2 = if (useDs) lregI(ry) else r[ry]; if (aluop != 0x0D) r1 = read16(r2)
                    }
                }
                if (doBasicAluOps(aluop, r0, r1, r2, aluop != 7)) r[rx] = aluLres and 0xFFFF
            }
            0x18, 0x19, 0x1A, 0x1B -> {
                icount -= 4
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                if (doBasicAluOps(aluop, r[rx], ximm and 0x3F, 0, true)) r[rx] = aluLres and 0xFFFF
            }
            0x0C, 0x0D, 0x0E, 0x0F -> {
                icount -= 6
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val addr = (r[REG_BP] + (ximm and 0x3F)) and 0xFFFF
                if (doBasicAluOps(aluop, r[rx], read16(addr), addr, true)) r[rx] = aluLres and 0xFFFF
            }
            0x1C, 0x1D, 0x1E, 0x1F -> {
                icount -= 5
                val aluop = (ximm ushr 12) and 15
                val rx = ((ximm and 0x0E00) ushr 9) + 8
                val a6 = ximm and 0x3F
                if (doBasicAluOps(aluop, r[rx], read16(a6), a6, true)) r[rx] = aluLres and 0xFFFF
            }
            else -> icount -= 2
        }
    }

    fun writeState(out: DataOutputStream) {
        for (v in r) out.writeInt(v)
        for (v in secbank) out.writeInt(v)
        out.writeInt(enableIrq); out.writeInt(enableFiq)
        out.writeInt(irq); out.writeInt(fiq)
        out.writeInt(firMove); out.writeInt(sb); out.writeInt(aq)
        out.writeInt(fra); out.writeInt(bnk); out.writeInt(ine)
        out.writeInt(pri); out.writeInt(sirq); out.writeInt(icount)
        out.writeBoolean(fault)
    }

    fun readState(inp: DataInputStream) {
        for (i in r.indices) r[i] = inp.readInt()
        for (i in secbank.indices) secbank[i] = inp.readInt()
        enableIrq = inp.readInt(); enableFiq = inp.readInt()
        irq = inp.readInt(); fiq = inp.readInt()
        firMove = inp.readInt(); sb = inp.readInt(); aq = inp.readInt()
        fra = inp.readInt(); bnk = inp.readInt(); ine = inp.readInt()
        pri = inp.readInt(); sirq = inp.readInt(); icount = inp.readInt()
        fault = inp.readBoolean()
    }
}
