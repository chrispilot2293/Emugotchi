package com.brickemupy.android.cores.t7

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.SVG

/**
 * One-time high-DPI SVG rasterizer and pixel cache for **TamaTown Tama-Go** and
 * **Tamagotchi Friends** LCD icons (`Tamagotchi_TamaGo_Icons_1to1.svg`,
 * `Tamagotchi_Friends_Icons_1to1.svg`) and the **Tamagotchi Friends** pastel scalloped-heart
 * icon backdrop (`Tamagotchi_Friends_Icon_Background.svg`).
 *
 * Pre-rasterized into flat primitive arrays on init so [T7ColorCore.renderFrame] performs
 * zero per-frame heap allocations across Phone PlayScreen, Full-Screen LCD, Dual-Link,
 * Widgets, and WearOS. Pure JVM unit tests safely run without calling [init].
 */
object T7SvgOverlay {
    const val CANVAS_W = 288
    const val CANVAS_H = 288
    const val ICON_CELL = 58 // 5 x 58 = 290 (~288 px wide, 57.6 px per 100-unit SVG icon cell)

    private const val ASSET_TAMAGO_ICONS = "shells/Tamagotchi_TamaGo_Icons_1to1.svg"
    private const val ASSET_FRIENDS_ICONS = "shells/Tamagotchi_Friends_Icons_1to1.svg"
    private const val ASSET_FRIENDS_BG = "shells/Tamagotchi_Friends_Icon_Background.svg"

    @Volatile
    private var initialized = false

    @Volatile
    var tamaGoIconAlphas: Array<ByteArray>? = null
        private set

    @Volatile
    var friendsIconAlphas: Array<ByteArray>? = null
        private set

    @Volatile
    var friendsBgArgb: IntArray? = null
        private set

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val assets = context.applicationContext.assets
            tamaGoIconAlphas = rasterizeIconSheet(assets, ASSET_TAMAGO_ICONS)
            friendsIconAlphas = rasterizeIconSheet(assets, ASSET_FRIENDS_ICONS)
            friendsBgArgb = rasterizeBackground(assets, ASSET_FRIENDS_BG)
            initialized = true
        }
    }

    private fun openAsset(
        assets: android.content.res.AssetManager,
        assetPath: String
    ): java.io.InputStream {
        return try {
            assets.open("bricks/$assetPath")
        } catch (_: Throwable) {
            assets.open(assetPath)
        }
    }

    private fun rasterizeIconSheet(
        assets: android.content.res.AssetManager,
        assetPath: String
    ): Array<ByteArray>? = runCatching {
        val svg = openAsset(assets, assetPath).use { SVG.getFromInputStream(it) }
        val sheetW = ICON_CELL * 5
        val sheetH = ICON_CELL * 2
        svg.documentWidth = sheetW.toFloat()
        svg.documentHeight = sheetH.toFloat()
        val bmp = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            svg.renderToCanvas(canvas)
            val sheetPx = IntArray(sheetW * sheetH)
            bmp.getPixels(sheetPx, 0, sheetW, 0, 0, sheetW, sheetH)
            Array(10) { idx ->
                val col = idx % 5
                val row = idx / 5
                val x0 = col * ICON_CELL
                val y0 = row * ICON_CELL
                val alpha = ByteArray(ICON_CELL * ICON_CELL)
                for (y in 0 until ICON_CELL) {
                    val srcRow = (y0 + y) * sheetW + x0
                    val dstRow = y * ICON_CELL
                    for (x in 0 until ICON_CELL) {
                        val px = sheetPx[srcRow + x]
                        val a = (px ushr 24) and 0xFF
                        // Icons are dark vector paths on transparent background; preserve exact AA alpha
                        alpha[dstRow + x] = a.toByte()
                    }
                }
                alpha
            }
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    private fun rasterizeBackground(
        assets: android.content.res.AssetManager,
        assetPath: String
    ): IntArray? = runCatching {
        val svg = openAsset(assets, assetPath).use { SVG.getFromInputStream(it) }
        svg.documentWidth = CANVAS_W.toFloat()
        svg.documentHeight = CANVAS_H.toFloat()
        val bmp = Bitmap.createBitmap(CANVAS_W, CANVAS_H, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            svg.renderToCanvas(canvas)
            val px = IntArray(CANVAS_W * CANVAS_H)
            bmp.getPixels(px, 0, CANVAS_W, 0, 0, CANVAS_W, CANVAS_H)
            px
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    /** Fast integer alpha-blend of straight/premultiplied [fgArgb] over opaque [bgArgb]. */
    fun blendOver(bgArgb: Int, fgArgb: Int): Int {
        val a = (fgArgb ushr 24) and 0xFF
        if (a <= 0) return bgArgb
        if (a >= 255) return fgArgb or (0xFF shl 24)
        val invA = 255 - a
        val br = (bgArgb ushr 16) and 0xFF
        val bg = (bgArgb ushr 8) and 0xFF
        val bb = bgArgb and 0xFF
        val fr = (fgArgb ushr 16) and 0xFF
        val fg = (fgArgb ushr 8) and 0xFF
        val fb = fgArgb and 0xFF
        val r = (fr * a + br * invA + 127) / 255
        val g = (fg * a + bg * invA + 127) / 255
        val b = (fb * a + bb * invA + 127) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Fast alpha-blend of an opaque [inkArgb] with per-pixel alpha [alpha] (`0..255`) over [bgArgb]. */
    fun blendInk(bgArgb: Int, inkArgb: Int, alpha: Int): Int {
        if (alpha <= 0) return bgArgb
        if (alpha >= 255) return inkArgb or (0xFF shl 24)
        val invA = 255 - alpha
        val br = (bgArgb ushr 16) and 0xFF
        val bg = (bgArgb ushr 8) and 0xFF
        val bb = bgArgb and 0xFF
        val fr = (inkArgb ushr 16) and 0xFF
        val fg = (inkArgb ushr 8) and 0xFF
        val fb = inkArgb and 0xFF
        val r = (fr * alpha + br * invA + 127) / 255
        val g = (fg * alpha + bg * invA + 127) / 255
        val b = (fb * alpha + bb * invA + 127) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
