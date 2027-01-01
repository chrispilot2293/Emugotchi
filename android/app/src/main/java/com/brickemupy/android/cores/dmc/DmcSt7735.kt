package com.brickemupy.android.cores.dmc

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Pure Kotlin port of TamaNest's Sitronix ST7735 LCD controller (`components/dmc/st7735.cpp`).
 * Stores the 128x128 RGB565 clipped GRAM view; visible Digimon Color / Pendulum Color
 * viewport is 96x96 starting at row y = 18 (`DMC_LCD_TOP`).
 */
class DmcSt7735 {
    companion object {
        const val GRAM_W = 0x200
        const val PANEL = 128
        const val VISIBLE_W = 96
        const val VISIBLE_H = 96
        const val LCD_TOP = 18
    }

    val fb = ShortArray(PANEL * PANEL)
    val dirty = ByteArray(8)

    var posx = 0
    var posy = 0
    var posminx = 0
    var posmaxx = 0
    var posminy = 0
    var posmaxy = 0
    var command = 0
    var commandStep = 0
    var madctl = 0
    var colmod = 0
    var pixelLatch = 0
    var pxWrites = 0

    var displayOn = false
    var sleep = true

    fun reset() {
        fb.fill(0)
        dirtyClear()
        posx = 0; posy = 0
        posminx = 0; posmaxx = 0; posminy = 0; posmaxy = 0
        command = 0; commandStep = 0
        madctl = 0; colmod = 0; pixelLatch = 0
        pxWrites = 0
        displayOn = false
        sleep = true
    }

    private fun softResetRegs() {
        posx = 0; posy = 0
        posminx = 0; posmaxx = 0; posminy = 0; posmaxy = 0
        commandStep = 0
        madctl = 0; colmod = 0; pixelLatch = 0
        displayOn = false
        sleep = true
    }

    fun dirtyClear() {
        dirty.fill(0)
    }

    fun dirtyAll() {
        dirty.fill(0xFF.toByte())
    }

    private fun storePixel(pixel: Int) {
        pxWrites++
        val idx = (if ((madctl and 0x20) != 0) (posx + posy * GRAM_W) else (posy + (129 - posx) * GRAM_W)) and 0xFFFF
        val ry = idx ushr 9
        val rx = idx and 0x1FF
        if (rx < PANEL && ry < PANEL) {
            fb[ry * PANEL + rx] = pixel.toShort()
            dirty[ry ushr 4] = (dirty[ry ushr 4].toInt() or (1 shl (rx ushr 4))).toByte()
        }
    }

    fun commandW(d: Int) {
        val cmd = d and 0xFF
        command = cmd
        commandStep = 0
        when (cmd) {
            0x01 -> softResetRegs()
            0x10 -> sleep = true
            0x11 -> sleep = false
            0x28 -> displayOn = false
            0x29 -> displayOn = true
            else -> Unit
        }
    }

    fun dataW(d: Int) {
        val byteVal = d and 0xFF
        when (command) {
            0x2B -> {
                when (commandStep) {
                    0 -> posminy = (byteVal shl 8) or (posminy and 0xFF)
                    1 -> posminy = (posminy and 0xFF00) or byteVal
                    2 -> posmaxy = (byteVal shl 8) or (posmaxy and 0xFF)
                    3 -> posmaxy = (posmaxy and 0xFF00) or byteVal
                }
                posy = posminy
            }
            0x2A -> {
                when (commandStep) {
                    0 -> posminx = (byteVal shl 8) or (posminx and 0xFF)
                    1 -> posminx = (posminx and 0xFF00) or byteVal
                    2 -> posmaxx = (byteVal shl 8) or (posmaxx and 0xFF)
                    3 -> posmaxx = (posmaxx and 0xFF00) or byteVal
                }
                posx = posminx
            }
            0x2C -> {
                pixelLatch = ((pixelLatch shl 8) or byteVal) and 0xFFFF
                if ((commandStep and 1) != 0) {
                    storePixel(pixelLatch)
                    posx++
                    if (posx > posmaxx) {
                        posx = posminx
                        posy++
                        if (posy > posmaxy) posy = posminy
                    }
                }
            }
            0x36 -> if (commandStep == 0) madctl = byteVal
            0x3A -> if (commandStep == 0) colmod = byteVal
        }
        commandStep++
    }

    fun fillRun(pixel: Int, count: Int) {
        if (command != 0x2C || count <= 0) return
        val px = pixel and 0xFFFF
        val pxShort = px.toShort()
        val mv = (madctl and 0x20) != 0
        pxWrites += count
        for (i in 0 until count) {
            val idx = (if (mv) (posx + posy * GRAM_W) else (posy + (129 - posx) * GRAM_W)) and 0xFFFF
            val ry = idx ushr 9
            val rx = idx and 0x1FF
            if (rx < PANEL && ry < PANEL) {
                fb[ry * PANEL + rx] = pxShort
                dirty[ry ushr 4] = (dirty[ry ushr 4].toInt() or (1 shl (rx ushr 4))).toByte()
            }
            posx++
            if (posx > posmaxx) {
                posx = posminx
                posy++
                if (posy > posmaxy) posy = posminy
            }
        }
        pixelLatch = px
        commandStep += count * 2
    }

    fun writeRun(src: ShortArray, srcOff: Int, count: Int) {
        if (command != 0x2C || count <= 0) return
        val mv = (madctl and 0x20) != 0
        pxWrites += count
        var last = pixelLatch
        for (i in 0 until count) {
            val pxShort = src[srcOff + i]
            last = pxShort.toInt() and 0xFFFF
            val idx = (if (mv) (posx + posy * GRAM_W) else (posy + (129 - posx) * GRAM_W)) and 0xFFFF
            val ry = idx ushr 9
            val rx = idx and 0x1FF
            if (rx < PANEL && ry < PANEL) {
                fb[ry * PANEL + rx] = pxShort
                dirty[ry ushr 4] = (dirty[ry ushr 4].toInt() or (1 shl (rx ushr 4))).toByte()
            }
            posx++
            if (posx > posmaxx) {
                posx = posminx
                posy++
                if (posy > posmaxy) posy = posminy
            }
        }
        pixelLatch = last
        commandStep += count * 2
    }

    /** Renders the visible 96x96 RGB565 area into ARGB8888 [outPixels]. */
    fun renderToArgb(outPixels: IntArray, keepAwake: Boolean = false) {
        val screenOn = (displayOn && !sleep) || (keepAwake && pxWrites > 0)
        if (!screenOn) {
            outPixels.fill(0xFF000000.toInt(), 0, VISIBLE_W * VISIBLE_H)
            return
        }
        var dst = 0
        for (y in 0 until VISIBLE_H) {
            val rowBase = (y + LCD_TOP) * PANEL
            for (x in 0 until VISIBLE_W) {
                val c = fb[rowBase + x].toInt() and 0xFFFF
                val r5 = (c ushr 11) and 0x1F
                val g6 = (c ushr 5) and 0x3F
                val b5 = c and 0x1F
                val r8 = (r5 shl 3) or (r5 ushr 2)
                val g8 = (g6 shl 2) or (g6 ushr 4)
                val b8 = (b5 shl 3) or (b5 ushr 2)
                outPixels[dst++] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
            }
        }
    }

    fun writeState(out: DataOutputStream) {
        out.writeInt(posx); out.writeInt(posy)
        out.writeInt(posminx); out.writeInt(posmaxx)
        out.writeInt(posminy); out.writeInt(posmaxy)
        out.writeInt(command); out.writeInt(commandStep)
        out.writeInt(madctl); out.writeInt(colmod)
        out.writeInt(pixelLatch); out.writeInt(pxWrites)
        out.writeBoolean(displayOn); out.writeBoolean(sleep)
        for (i in fb.indices) out.writeShort(fb[i].toInt())
    }

    fun readState(inp: DataInputStream) {
        posx = inp.readInt(); posy = inp.readInt()
        posminx = inp.readInt(); posmaxx = inp.readInt()
        posminy = inp.readInt(); posmaxy = inp.readInt()
        command = inp.readInt(); commandStep = inp.readInt()
        madctl = inp.readInt(); colmod = inp.readInt()
        pixelLatch = inp.readInt(); pxWrites = inp.readInt()
        displayOn = inp.readBoolean(); sleep = inp.readBoolean()
        for (i in fb.indices) fb[i] = inp.readShort()
        dirtyAll()
    }
}
