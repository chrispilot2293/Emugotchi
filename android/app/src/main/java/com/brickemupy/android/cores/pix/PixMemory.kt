package com.brickemupy.android.cores.pix

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Sparse 4 KB page memory map for the Sonix SNC7320A Tamagotchi Pix
 * (ported from `maragotchi/tamacube/firmware/pix/pc_core/pix_machine.c`):
 * - `0x0000_0000` (64 KB): boot program RAM (refilled from flash `0x1000..0x10FFF` on power-up)
 * - `0x0001_0000` (192 KB): extended program RAM (sparse 48 pages)
 * - `0x0800_0000` (64 KB): mask ROM stand-in (chip ID, flash ID, fatal stub, BKPT elsewhere)
 * - `0x1000_0000` (1 MB): flash XIP cache window -> flash `0x11000..0x110FFF` (read-only)
 * - `0x1800_0000` (256 KB): fast RAM (sparse 64 pages)
 * - `0x2000_0000` (4 KB): small RAM (sparse 1 page)
 * - `0x3000_0000` (8 MB): main SDRAM (sparse 2048 pages)
 * - `0x4005_1000` (28 KB): PPU RAM (7 pages)
 * - `0x6000_0000` (8 MB): NOR flash (bits only clear on write; erased via FlashCtl)
 */
class PixMemory(val flash: ByteArray) {
    companion object {
        const val PIX_BOOT_BYTES = 0x10000
        const val PIX_FLASH_BYTES = 0x800000
        const val PIX_FLASH_PAGES = PIX_FLASH_BYTES ushr 12 // 2048
        const val PPU_BYTES = 0x7000
        const val FLASH_ID = 0x00C8_4017
        const val MISS_LONG = Long.MIN_VALUE

        private val ZERO_PAGE = ByteArray(4096)
    }

    val boot = ByteArray(PIX_BOOT_BYTES)
    val ppu = ByteArray(PPU_BYTES)
    val flashDirty = BooleanArray(PIX_FLASH_PAGES)

    private val pgProg = arrayOfNulls<ByteArray>(48)
    private val pgFast = arrayOfNulls<ByteArray>(64)
    private val pgSmall = arrayOfNulls<ByteArray>(1)
    private val pgRam = arrayOfNulls<ByteArray>(2048)

    private val mromBkpt = ByteArray(4096)
    private val mrom1 = ByteArray(4096)
    private val mrom6 = ByteArray(4096)
    private val mromF = ByteArray(4096)

    init {
        initMaskRom()
    }

    private fun initMaskRom() {
        var i = 0
        while (i < 4096) {
            mromBkpt[i] = 0x00
            mromBkpt[i + 1] = 0xBE.toByte()
            i += 2
        }
        mromBkpt.copyInto(mrom1)
        mromBkpt.copyInto(mrom6)
        mromBkpt.copyInto(mromF)
        // 0x0800_FFF8: chipid 0x99D648D9
        mromF[0xFF8] = 0xD9.toByte()
        mromF[0xFF9] = 0x48
        mromF[0xFFA] = 0xD6.toByte()
        mromF[0xFFB] = 0x99.toByte()
        // 0x0800_603C: ldr r0, [pc]; bx lr; .word FLASH_ID
        mrom6[0x03C] = 0x00; mrom6[0x03D] = 0x48; mrom6[0x03E] = 0x70; mrom6[0x03F] = 0x47
        mrom6[0x040] = (FLASH_ID and 0xFF).toByte()
        mrom6[0x041] = ((FLASH_ID ushr 8) and 0xFF).toByte()
        mrom6[0x042] = ((FLASH_ID ushr 16) and 0xFF).toByte()
        mrom6[0x043] = ((FLASH_ID ushr 24) and 0xFF).toByte()
        // 0x0800_1490: movs r0, #0; bx lr
        mrom1[0x490] = 0x00; mrom1[0x491] = 0x20; mrom1[0x492] = 0x70; mrom1[0x493] = 0x47
    }

    fun clearAllRam() {
        pgProg.fill(null)
        pgFast.fill(null)
        pgSmall.fill(null)
        pgRam.fill(null)
        ppu.fill(0)
    }

    fun loadBootFromFlash() {
        val len = minOf(PIX_BOOT_BYTES, (flash.size - 0x1000).coerceAtLeast(0))
        if (len > 0) flash.copyInto(boot, 0, 0x1000, 0x1000 + len)
        if (len < PIX_BOOT_BYTES) boot.fill(0, len, PIX_BOOT_BYTES)
    }

    fun flashErase(at: Int, n: Int) {
        val start = at.coerceAtLeast(0)
        val end = (at.toLong() + n.toLong()).coerceAtMost(flash.size.toLong()).toInt()
        if (start >= end) return
        flash.fill(0xFF.toByte(), start, end)
        var pg = start ushr 12
        val endPg = (end - 1) ushr 12
        while (pg <= endPg && pg < PIX_FLASH_PAGES) {
            flashDirty[pg] = true
            pg++
        }
    }

    fun isMapped(a: Int, n: Int): Boolean {
        if (n <= 0) return true
        val u = a.toLong() and 0xFFFF_FFFFL
        val end = u + n.toLong()
        return when {
            u < 0x40000L -> end <= 0x40000L
            u in 0x0800_0000L until 0x0801_0000L -> end <= 0x0801_0000L
            u in 0x1000_0000L until 0x1010_0000L -> end <= 0x1010_0000L
            u in 0x1800_0000L until 0x1804_0000L -> end <= 0x1804_0000L
            u in 0x2000_0000L until 0x2000_1000L -> end <= 0x2000_1000L
            u in 0x3000_0000L until 0x3080_0000L -> end <= 0x3080_0000L
            u in 0x6000_0000L until (0x6000_0000L + flash.size) -> end <= 0x6000_0000L + flash.size
            else -> false
        }
    }

    private fun readPageFor(a: Int): ByteArray? {
        val hi = a ushr 24
        when (hi) {
            0x00 -> {
                if (a < PIX_BOOT_BYTES) return boot // handled with full offset in fast path
                val idx = (a - PIX_BOOT_BYTES) ushr 12
                return if (idx in 0 until 48) pgProg[idx] ?: ZERO_PAGE else null
            }
            0x08 -> {
                val off = a - 0x0800_0000
                if (off < 0 || off >= 0x10000) return null
                return when (off ushr 12) {
                    1 -> mrom1
                    6 -> mrom6
                    15 -> mromF
                    else -> mromBkpt
                }
            }
            0x18 -> {
                val idx = (a - 0x1800_0000) ushr 12
                return if (idx in 0 until 64) pgFast[idx] ?: ZERO_PAGE else null
            }
            0x20 -> {
                return if ((a and 0xFFFF_F000.toInt()) == 0x2000_0000) pgSmall[0] ?: ZERO_PAGE else null
            }
            0x30 -> {
                val idx = (a - 0x3000_0000) ushr 12
                return if (idx in 0 until 2048) pgRam[idx] ?: ZERO_PAGE else null
            }
            else -> return null
        }
    }

    private fun allocRamPage(a: Int): ByteArray? {
        return when (a ushr 24) {
            0x00 -> {
                val idx = (a - PIX_BOOT_BYTES) ushr 12
                if (idx !in 0 until 48) return null
                pgProg[idx] ?: ByteArray(4096).also { pgProg[idx] = it }
            }
            0x18 -> {
                val idx = (a - 0x1800_0000) ushr 12
                if (idx !in 0 until 64) return null
                pgFast[idx] ?: ByteArray(4096).also { pgFast[idx] = it }
            }
            0x20 -> {
                if ((a and 0xFFFF_F000.toInt()) != 0x2000_0000) return null
                pgSmall[0] ?: ByteArray(4096).also { pgSmall[0] = it }
            }
            0x30 -> {
                val idx = (a - 0x3000_0000) ushr 12
                if (idx !in 0 until 2048) return null
                pgRam[idx] ?: ByteArray(4096).also { pgRam[idx] = it }
            }
            else -> null
        }
    }

    private fun existingRamPage(a: Int): ByteArray? = when (a ushr 24) {
        0x00 -> {
            val idx = (a - PIX_BOOT_BYTES) ushr 12
            if (idx in 0 until 48) pgProg[idx] else null
        }
        0x18 -> {
            val idx = (a - 0x1800_0000) ushr 12
            if (idx in 0 until 64) pgFast[idx] else null
        }
        0x20 -> if ((a and 0xFFFF_F000.toInt()) == 0x2000_0000) pgSmall[0] else null
        0x30 -> {
            val idx = (a - 0x3000_0000) ushr 12
            if (idx in 0 until 2048) pgRam[idx] else null
        }
        else -> null
    }

    fun fetch16(pc: Int): Int {
        val hi = pc ushr 24
        if (hi == 0x10) {
            val off = (pc - 0x1000_0000) + 0x11000
            if (pc >= 0x1000_0000 && pc < 0x1010_0000 && off + 1 < flash.size) {
                return (flash[off].toInt() and 0xFF) or ((flash[off + 1].toInt() and 0xFF) shl 8)
            }
        } else if (hi == 0x00 && pc >= 0 && pc + 1 < PIX_BOOT_BYTES) {
            return (boot[pc].toInt() and 0xFF) or ((boot[pc + 1].toInt() and 0xFF) shl 8)
        }
        return tryRead16(pc)
    }

    fun tryRead8(a: Int): Int {
        val hi = a ushr 24
        when (hi) {
            0x00 -> {
                if (a in 0 until PIX_BOOT_BYTES) return boot[a].toInt() and 0xFF
                val idx = (a - PIX_BOOT_BYTES) ushr 12
                if (idx in 0 until 48) return (pgProg[idx] ?: return 0)[a and 0xFFF].toInt() and 0xFF
                return -1
            }
            0x10 -> {
                val off = a - 0x1000_0000
                if (off in 0 until 0x100000) {
                    val fOff = 0x11000 + off
                    return if (fOff < flash.size) flash[fOff].toInt() and 0xFF else 0
                }
                return -1
            }
            0x30 -> {
                val idx = (a - 0x3000_0000) ushr 12
                if (idx in 0 until 2048) return (pgRam[idx] ?: return 0)[a and 0xFFF].toInt() and 0xFF
                return -1
            }
            0x18 -> {
                val idx = (a - 0x1800_0000) ushr 12
                if (idx in 0 until 64) return (pgFast[idx] ?: return 0)[a and 0xFFF].toInt() and 0xFF
                return -1
            }
            0x60 -> {
                val off = a - 0x6000_0000
                if (off in 0 until flash.size) return flash[off].toInt() and 0xFF
                return -1
            }
            0x40 -> {
                val off = a - 0x4005_1000
                if (off in 0 until PPU_BYTES) return ppu[off].toInt() and 0xFF
                return -1
            }
            0x08, 0x20 -> {
                val p = readPageFor(a) ?: return -1
                return p[a and 0xFFF].toInt() and 0xFF
            }
            else -> return -1
        }
    }

    fun tryRead16(a: Int): Int {
        val hi = a ushr 24
        if ((a and 0xFFF) <= 4094) {
            when (hi) {
                0x00 -> if (a in 0 until PIX_BOOT_BYTES - 1) {
                    return (boot[a].toInt() and 0xFF) or ((boot[a + 1].toInt() and 0xFF) shl 8)
                }
                0x10 -> {
                    val off = a - 0x1000_0000
                    if (off in 0 until 0xFFFFF) {
                        val fOff = 0x11000 + off
                        if (fOff + 1 < flash.size) {
                            return (flash[fOff].toInt() and 0xFF) or ((flash[fOff + 1].toInt() and 0xFF) shl 8)
                        }
                    }
                }
                0x30 -> {
                    val idx = (a - 0x3000_0000) ushr 12
                    if (idx in 0 until 2048) {
                        val p = pgRam[idx] ?: return 0
                        val o = a and 0xFFF
                        return (p[o].toInt() and 0xFF) or ((p[o + 1].toInt() and 0xFF) shl 8)
                    }
                }
                0x40 -> {
                    val off = a - 0x4005_1000
                    if (off in 0 until PPU_BYTES - 1) {
                        return (ppu[off].toInt() and 0xFF) or ((ppu[off + 1].toInt() and 0xFF) shl 8)
                    }
                }
                0x60 -> {
                    val off = a - 0x6000_0000
                    if (off in 0 until flash.size - 1) {
                        return (flash[off].toInt() and 0xFF) or ((flash[off + 1].toInt() and 0xFF) shl 8)
                    }
                }
            }
        }
        val b0 = tryRead8(a)
        if (b0 < 0) return -1
        val b1 = tryRead8(a + 1)
        if (b1 < 0) return -1
        return b0 or (b1 shl 8)
    }

    fun tryRead32Fast(a: Int): Long {
        val hi = a ushr 24
        if ((a and 0xFFF) <= 4092) {
            when (hi) {
                0x00 -> if (a in 0 until PIX_BOOT_BYTES - 3) {
                    return le32(boot, a).toLong() and 0xFFFF_FFFFL
                }
                0x10 -> {
                    val off = a - 0x1000_0000
                    if (off in 0 until 0xFFFFD) {
                        val fOff = 0x11000 + off
                        if (fOff + 3 < flash.size) return le32(flash, fOff).toLong() and 0xFFFF_FFFFL
                    }
                }
                0x30 -> {
                    val idx = (a - 0x3000_0000) ushr 12
                    if (idx in 0 until 2048) {
                        val p = pgRam[idx] ?: return 0L
                        return le32(p, a and 0xFFF).toLong() and 0xFFFF_FFFFL
                    }
                }
                0x18 -> {
                    val idx = (a - 0x1800_0000) ushr 12
                    if (idx in 0 until 64) {
                        val p = pgFast[idx] ?: return 0L
                        return le32(p, a and 0xFFF).toLong() and 0xFFFF_FFFFL
                    }
                }
                0x40 -> {
                    val off = a - 0x4005_1000
                    if (off in 0 until PPU_BYTES - 3) return le32(ppu, off).toLong() and 0xFFFF_FFFFL
                }
                0x60 -> {
                    val off = a - 0x6000_0000
                    if (off in 0 until flash.size - 3) return le32(flash, off).toLong() and 0xFFFF_FFFFL
                }
            }
        }
        val b0 = tryRead8(a)
        if (b0 < 0) return MISS_LONG
        val b1 = tryRead8(a + 1)
        val b2 = tryRead8(a + 2)
        val b3 = tryRead8(a + 3)
        if (b1 < 0 || b2 < 0 || b3 < 0) return MISS_LONG
        val w = b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        return w.toLong() and 0xFFFF_FFFFL
    }

    fun tryWrite8(a: Int, v: Int): Boolean {
        val hi = a ushr 24
        val b = (v and 0xFF).toByte()
        when (hi) {
            0x00 -> {
                if (a in 0 until PIX_BOOT_BYTES) { boot[a] = b; return true }
                val idx = (a - PIX_BOOT_BYTES) ushr 12
                if (idx in 0 until 48) {
                    val p = pgProg[idx] ?: if (v and 0xFF == 0) return true else ByteArray(4096).also { pgProg[idx] = it }
                    p[a and 0xFFF] = b
                    return true
                }
                return false
            }
            0x30 -> {
                val idx = (a - 0x3000_0000) ushr 12
                if (idx in 0 until 2048) {
                    val p = pgRam[idx] ?: if (v and 0xFF == 0) return true else ByteArray(4096).also { pgRam[idx] = it }
                    p[a and 0xFFF] = b
                    return true
                }
                return false
            }
            0x18 -> {
                val idx = (a - 0x1800_0000) ushr 12
                if (idx in 0 until 64) {
                    val p = pgFast[idx] ?: if (v and 0xFF == 0) return true else ByteArray(4096).also { pgFast[idx] = it }
                    p[a and 0xFFF] = b
                    return true
                }
                return false
            }
            0x20 -> {
                if ((a and 0xFFFF_F000.toInt()) == 0x2000_0000) {
                    val p = pgSmall[0] ?: if (v and 0xFF == 0) return true else ByteArray(4096).also { pgSmall[0] = it }
                    p[a and 0xFFF] = b
                    return true
                }
                return false
            }
            0x40 -> {
                val off = a - 0x4005_1000
                if (off in 0 until PPU_BYTES) { ppu[off] = b; return true }
                return false
            }
            0x60 -> {
                val off = a - 0x6000_0000
                if (off in 0 until flash.size) {
                    // NOR flash programming: bits can only transition 1 -> 0
                    flash[off] = ((flash[off].toInt() and 0xFF) and (v and 0xFF)).toByte()
                    val pg = off ushr 12
                    if (pg < PIX_FLASH_PAGES) flashDirty[pg] = true
                    return true
                }
                return false
            }
            else -> return false
        }
    }

    fun tryWrite16(a: Int, v: Int): Boolean {
        if (!tryWrite8(a, v)) return false
        return tryWrite8(a + 1, v ushr 8)
    }

    fun tryWrite32(a: Int, v: Int): Boolean {
        val hi = a ushr 24
        if ((a and 0xFFF) <= 4092) {
            when (hi) {
                0x00 -> if (a in 0 until PIX_BOOT_BYTES - 3) {
                    putLe32(boot, a, v); return true
                }
                0x30 -> {
                    val idx = (a - 0x3000_0000) ushr 12
                    if (idx in 0 until 2048) {
                        val p = pgRam[idx] ?: if (v == 0) return true else ByteArray(4096).also { pgRam[idx] = it }
                        putLe32(p, a and 0xFFF, v); return true
                    }
                }
                0x18 -> {
                    val idx = (a - 0x1800_0000) ushr 12
                    if (idx in 0 until 64) {
                        val p = pgFast[idx] ?: if (v == 0) return true else ByteArray(4096).also { pgFast[idx] = it }
                        putLe32(p, a and 0xFFF, v); return true
                    }
                }
                0x40 -> {
                    val off = a - 0x4005_1000
                    if (off in 0 until PPU_BYTES - 3) { putLe32(ppu, off, v); return true }
                }
            }
        }
        return tryWrite8(a, v) && tryWrite8(a + 1, v ushr 8) &&
            tryWrite8(a + 2, v ushr 16) && tryWrite8(a + 3, v ushr 24)
    }

    // Host DMA / peripheral bulk reads & writes (direct, bypasses NOR mask for RAM, marks dirty for flash)
    fun hostRead(addr: Int, out: ByteArray, outOff: Int, n: Int): Boolean {
        for (i in 0 until n) {
            val v = tryRead8(addr + i)
            if (v < 0) return false
            out[outOff + i] = v.toByte()
        }
        return true
    }

    fun hostWrite(addr: Int, inp: ByteArray, inOff: Int, n: Int): Boolean {
        for (i in 0 until n) {
            val a = addr + i
            val b = inp[inOff + i]
            val hi = a ushr 24
            if (hi == 0x60) {
                val off = a - 0x6000_0000
                if (off !in 0 until flash.size) return false
                flash[off] = b
                val pg = off ushr 12
                if (pg < PIX_FLASH_PAGES) flashDirty[pg] = true
            } else if (!tryWrite8(a, b.toInt() and 0xFF)) {
                return false
            }
        }
        return true
    }

    private fun isZeroPage(p: ByteArray): Boolean {
        for (b in p) if (b.toInt() != 0) return false
        return true
    }

    fun writeState(out: DataOutputStream) {
        out.write(boot)
        out.write(ppu)
        val nonZero = ArrayList<Pair<Int, ByteArray>>(256)
        for (i in pgProg.indices) pgProg[i]?.let { if (!isZeroPage(it)) nonZero.add((PIX_BOOT_BYTES + (i shl 12)) to it) }
        for (i in pgFast.indices) pgFast[i]?.let { if (!isZeroPage(it)) nonZero.add((0x1800_0000 + (i shl 12)) to it) }
        pgSmall[0]?.let { if (!isZeroPage(it)) nonZero.add(0x2000_0000 to it) }
        for (i in pgRam.indices) pgRam[i]?.let { if (!isZeroPage(it)) nonZero.add((0x3000_0000 + (i shl 12)) to it) }
        out.writeInt(nonZero.size)
        for ((addr, page) in nonZero) {
            out.writeInt(addr)
            out.write(page)
        }
    }

    fun readState(inp: DataInputStream) {
        clearAllRam()
        inp.readFully(boot)
        inp.readFully(ppu)
        val count = inp.readInt().coerceIn(0, 4096)
        for (i in 0 until count) {
            val addr = inp.readInt()
            val page = allocRamPage(addr) ?: ByteArray(4096)
            inp.readFully(page)
        }
    }

    private fun le32(buf: ByteArray, o: Int): Int =
        (buf[o].toInt() and 0xFF) or
            ((buf[o + 1].toInt() and 0xFF) shl 8) or
            ((buf[o + 2].toInt() and 0xFF) shl 16) or
            ((buf[o + 3].toInt() and 0xFF) shl 24)

    private fun putLe32(buf: ByteArray, o: Int, v: Int) {
        buf[o] = (v and 0xFF).toByte()
        buf[o + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[o + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[o + 3] = ((v ushr 24) and 0xFF).toByte()
    }
}
