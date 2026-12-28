package com.brickemupy.android.cores.pix

/**
 * Pure Kotlin port of `maragotchi/tamacube/firmware/pix/pc_core/pix_ppu.c`:
 * Sonix SNC7320A 128x128 Picture Processing Unit renderer (bitmap layer, up to 256 sprites
 * with 2/4/6/8 bpp, X/Y flip, affine scale/rotate, alpha blending, global fade-to-black/white,
 * and RGB565 scanline read-back for Pix camera photos).
 */
class PixPpu(
    private val mem: PixMemory,
    private val ioGet: (Int) -> Int
) {
    companion object {
        const val PIX_W = 128
        const val PIX_H = 128
        private const val LINE_ATTR = 0x0000
        private const val LINE_LOW = 0x0800
        private const val PALETTE = 0x3800
        private const val SPRITES = 0x5800
        private const val MATRICES = 0x6000
        private const val DISP = 0x4005_0000
        private const val CLR888 = Int.MIN_VALUE

        private val BOX_SHIFT = intArrayOf(0, 1, 3, 2)
        private val W5 = intArrayOf(
            0, 8, 16, 24, 32, 41, 49, 57, 65, 74, 82, 90, 98, 106, 115, 123,
            131, 139, 148, 156, 164, 172, 180, 189, 197, 205, 213, 222, 230, 238, 246, 255
        )
        private val W6 = intArrayOf(
            0, 4, 8, 12, 16, 20, 24, 28, 32, 36, 40, 44, 48, 52, 56, 60,
            64, 68, 72, 76, 80, 85, 89, 93, 97, 101, 105, 109, 113, 117, 121, 125,
            129, 133, 137, 141, 145, 149, 153, 157, 161, 165, 170, 174, 178, 182, 186, 190,
            194, 198, 202, 206, 210, 214, 218, 222, 226, 230, 234, 238, 242, 246, 250, 255
        )
    }

    private class Sprite {
        var on = false
        var affine = false
        var flipX = false
        var flipY = false
        var half = false
        var blend = false
        var w = 0; var h = 0; var bw = 0; var bh = 0
        var left = 0; var top = 0; var bpp = 0; var palbase = 0
        var pa = 0; var pb = 0; var pc = 0; var pd = 0
        var ox = 0; var oy = 0
        var data = 0; var size = 0
    }

    private val sprites = Array(256) { Sprite() }
    private val pal888 = IntArray(4096)
    private val firstSpr = IntArray(PIX_H)
    private val lineBuf = IntArray(PIX_W)

    private var bg888 = 0
    private var bitmapOn = false
    private var blendLevel = 16
    private var fadeLv = 0
    private var fadeTo = 0
    private var nspr = 0
    private var banks = 0

    private fun u16at(off: Int): Int {
        val pm = mem.ppu
        return (pm[off].toInt() and 0xFF) or ((pm[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun s16at(off: Int): Int = u16at(off).toShort().toInt()

    private fun solid(s: Sprite): Boolean {
        val count = 1 shl s.bpp
        for (i in 0 until count) {
            if ((u16at(PALETTE + 2 * ((s.palbase + i) and 0xFFF)) and 0x8000) != 0) return false
        }
        return true
    }

    private fun setup(): Boolean {
        val bg = ioGet(DISP + 0x70) and 0xFFFF
        val ctrl = ioGet(DISP + 0x10)
        bitmapOn = (ctrl and 8) != 0 && (ctrl and 1) != 0 && (ioGet(DISP + 0x00) and 1) != 0
        blendLevel = (ioGet(DISP + 0x6C) and 0x1F).coerceAtMost(16)
        val fade = ioGet(DISP + 0x74)
        fadeLv = 0; fadeTo = 0
        if ((fade and 0x80) != 0) {
            fadeLv = (fade and 0x1F).coerceAtMost(16)
            fadeTo = if ((fade and 0x20) != 0) 0 else 255
        }
        if (fadeLv == 16) return false

        val seg = ioGet(DISP + 0x4C)
        nspr = 0
        banks = 0
        if (seg != 0) {
            for (n in 0 until 256) {
                val o = SPRITES + 8 * n
                val tile = u16at(o)
                val sx = u16at(o + 2)
                val sy = u16at(o + 4)
                val attr = u16at(o + 6)
                val s = sprites[n]
                s.on = false
                if ((attr and 0x8000) == 0) continue
                if ((attr and 0x4000) != 0 && blendLevel == 0) continue
                s.w = 8 shl ((sy ushr 10) and 7)
                s.h = 8 shl ((sy ushr 13) and 7)
                s.bpp = ((attr and 3) + 1) * 2
                val x = (sx and 0x3FF) - if ((attr and 0x40) != 0) 0x400 else 0
                var y = sy and 0x3FF
                if ((y and 0x200) != 0) y -= 0x400
                s.affine = (attr and 0x80) != 0
                if (s.affine) {
                    val sh = BOX_SHIFT[(attr ushr 4) and 3]
                    val m = MATRICES + 16 * (sx ushr 10)
                    s.bw = s.w shl sh
                    s.bh = s.h shl sh
                    s.pa = s16at(m); s.pb = s16at(m + 2); s.pc = s16at(m + 4); s.pd = s16at(m + 6)
                    s.ox = u16at(m + 8) or (u16at(m + 10) shl 16)
                    s.oy = u16at(m + 12) or (u16at(m + 14) shl 16)
                } else {
                    s.bw = s.w; s.bh = s.h
                }
                s.left = PIX_W / 2 + x - s.bw / 2
                s.top = PIX_H / 2 - y - s.bh / 2
                if (s.left >= PIX_W || s.top >= PIX_H || s.left + s.bw <= 0 || s.top + s.bh <= 0) continue
                s.size = (s.w * s.h * s.bpp) ushr 3
                s.data = seg + tile * s.size
                if (!mem.isMapped(s.data, s.size)) continue
                s.palbase = ((attr ushr 8) and 15) * if (s.bpp == 8) 256 else 16
                s.flipX = (attr and 4) != 0
                s.flipY = (attr and 8) != 0
                s.half = s.w * s.bpp == 16
                s.blend = (attr and 0x4000) != 0 && blendLevel < 16
                s.on = true
                nspr = n + 1
                banks = banks or (1 shl (s.palbase ushr 8)) or (1 shl (((s.palbase + (1 shl s.bpp) - 1) ushr 8) and 15))
            }
        }

        firstSpr.fill(0)
        for (n in 0 until nspr) {
            val s = sprites[n]
            if (!s.on || s.affine || s.blend || s.left > 0 || s.left + s.bw < PIX_W || !solid(s)) continue
            val y0 = s.top.coerceAtLeast(0)
            val y1 = (s.top + s.bh).coerceAtMost(PIX_H)
            for (py in y0 until y1) firstSpr[py] = n + 1
        }

        bg888 = (W5[bg ushr 11] shl 16) or (W6[(bg ushr 5) and 63] shl 8) or W5[bg and 31]

        // Populate reachable 256-entry palette banks
        var i = 0
        while (i < 4096) {
            if (((banks ushr (i ushr 8)) and 1) == 0) {
                i += 256
                continue
            }
            for (k in 0 until 256) {
                val c = u16at(PALETTE + 2 * (i + k))
                pal888[i + k] = if ((c and 0x8000) != 0) CLR888
                else (W5[(c ushr 10) and 31] shl 16) or (W5[(c ushr 5) and 31] shl 8) or W5[c and 31]
            }
            i += 256
        }
        return true
    }

    private fun bitmapLineAddr(py: Int): Int {
        val lo = u16at(LINE_LOW + 2 * py)
        val hi = (u16at(LINE_ATTR + 2 * (py ushr 1)) ushr (8 * (py and 1))) and 0xFF
        val a = 0x3000_0000 + ((hi shl 16) or lo)
        return if (mem.isMapped(a, 2 * PIX_W)) a else 0
    }

    private fun spritePixelIndex(s: Sprite, tx: Int, ty: Int): Int {
        val row = if (s.half) ty xor 1 else ty
        val rb = (row * s.w * s.bpp) ushr 3
        val bit = tx * s.bpp
        val byteOff = rb + (bit ushr 3)
        var v = mem.tryRead8(s.data + byteOff).coerceAtLeast(0)
        if (byteOff + 1 < s.size) {
            v = v or (mem.tryRead8(s.data + byteOff + 1).coerceAtLeast(0) shl 8)
        }
        return (v ushr (bit and 7)) and ((1 shl s.bpp) - 1)
    }

    private fun mix888(t: Int, o: Int, l: Int, il: Int): Int {
        val rb = (((t and 0xFF00FF) * l + (o and 0xFF00FF) * il) ushr 4) and 0xFF00FF
        val g = (((t and 0x00FF00) * l + (o and 0x00FF00) * il) ushr 4) and 0x00FF00
        return rb or g
    }

    private fun renderLine888(py: Int, line: IntArray) {
        var n = firstSpr[py]
        var bmpAddr = 0
        if (n == 0) {
            if (bitmapOn) bmpAddr = bitmapLineAddr(py)
            if (bmpAddr != 0) {
                for (x in 0 until PIX_W) {
                    val v = mem.tryRead16(bmpAddr + 2 * x).coerceAtLeast(0)
                    line[x] = (W5[v ushr 11] shl 16) or (W6[(v ushr 5) and 63] shl 8) or W5[v and 31]
                }
            } else {
                line.fill(bg888)
            }
        } else {
            n--
        }

        val l = blendLevel
        val il = 16 - l
        while (n < nspr) {
            val s = sprites[n]
            n++
            if (!s.on) continue
            val by = py - s.top
            if (by < 0 || by >= s.bh) continue
            val bx0 = if (s.left < 0) -s.left else 0
            val bx1 = minOf(PIX_W - s.left, s.bw)
            if (!s.affine) {
                val ty = if (s.flipY) s.h - 1 - by else by
                val row = if (s.half) ty xor 1 else ty
                val rb = (row * s.w * s.bpp) ushr 3
                val bpp = s.bpp
                val mask = (1 shl bpp) - 1
                val palBase = s.palbase
                for (bx in bx0 until bx1) {
                    val tx = if (s.flipX) s.w - 1 - bx else bx
                    val pxIdx = if (bpp == 8) {
                        mem.tryRead8(s.data + rb + tx).coerceAtLeast(0)
                    } else if (bpp == 4) {
                        val b = mem.tryRead8(s.data + rb + (tx ushr 1)).coerceAtLeast(0)
                        if ((tx and 1) != 0) (b ushr 4) and 15 else b and 15
                    } else if (bpp == 2) {
                        val b = mem.tryRead8(s.data + rb + (tx ushr 2)).coerceAtLeast(0)
                        (b ushr (2 * (tx and 3))) and 3
                    } else {
                        spritePixelIndex(s, tx, ty)
                    }
                    val c = pal888[(palBase + (pxIdx and mask)) and 0xFFF]
                    if (c == CLR888) continue
                    val ox = s.left + bx
                    line[ox] = if (s.blend) mix888(c, line[ox], l, il) else c
                }
            } else {
                var fx = s.pa.toLong() * bx0 + s.pb.toLong() * by + s.ox.toLong()
                var fy = s.pc.toLong() * bx0 + s.pd.toLong() * by + s.oy.toLong()
                val wl = s.w.toLong() shl 8
                val hl = s.h.toLong() shl 8
                val palBase = s.palbase
                for (bx in bx0 until bx1) {
                    if (fx in 0L until wl && fy in 0L until hl) {
                        var tx = (fx shr 8).toInt()
                        var ty = (fy shr 8).toInt()
                        if (s.flipX) tx = s.w - 1 - tx
                        if (s.flipY) ty = s.h - 1 - ty
                        val pxIdx = spritePixelIndex(s, tx, ty)
                        val c = pal888[(palBase + pxIdx) and 0xFFF]
                        if (c != CLR888) {
                            val ox = s.left + bx
                            line[ox] = if (s.blend) mix888(c, line[ox], l, il) else c
                        }
                    }
                    fx += s.pa.toLong()
                    fy += s.pc.toLong()
                }
            }
        }

        if (fadeLv != 0) {
            val k = 16 - fadeLv
            val t = fadeTo * fadeLv
            val trb = (t shl 16) or t
            val tg = t shl 8
            for (x in 0 until PIX_W) {
                val v = line[x]
                val rb = (((v and 0xFF00FF) * k + trb) ushr 4) and 0xFF00FF
                val g = (((v and 0x00FF00) * k + tg) ushr 4) and 0x00FF00
                line[x] = rb or g
            }
        }
    }

    fun renderArgb(powerOn: Boolean, outPixels: IntArray) {
        if (outPixels.size < PIX_W * PIX_H) return
        if (!powerOn) {
            outPixels.fill(0xFF000000.toInt(), 0, PIX_W * PIX_H)
            return
        }
        if (!setup()) {
            val fill = if (fadeTo != 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            outPixels.fill(fill, 0, PIX_W * PIX_H)
            return
        }
        for (py in 0 until PIX_H) {
            renderLine888(py, lineBuf)
            val rowOff = py * PIX_W
            for (x in 0 until PIX_W) {
                outPixels[rowOff + x] = (0xFF shl 24) or (lineBuf[x] and 0x00FFFFFF)
            }
        }
    }

    fun renderRow565(py: Int, out565: IntArray) {
        if (!setup()) {
            val fill = if (fadeTo != 0) 0xFFFF else 0
            out565.fill(fill, 0, PIX_W)
            return
        }
        renderLine888(py, lineBuf)
        for (x in 0 until PIX_W) {
            val v = lineBuf[x]
            out565[x] = ((v ushr 8) and 0xF800) or ((v ushr 5) and 0x07E0) or ((v ushr 3) and 0x001F)
        }
    }
}
