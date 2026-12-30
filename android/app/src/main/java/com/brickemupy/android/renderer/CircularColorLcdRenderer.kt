package com.brickemupy.android.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared circular display renderer for Wear OS (App & Watch Face).
 *
 * True Color Tamagotchi / M!x / ON / Meets / Paradise modes:
 *  - [MODE_CROPPED]: True full-screen edge-to-edge center crop (fills 100% of circular display).
 *  - [MODE_WRAP]: Full-screen Elliptical Grid (Fernandez-Guasti squircle) mesh warp that wraps
 *    every border and corner pixel smoothly onto the circular screen radius with zero cut-off.
 *  - [MODE_FIT]: Inscribed square fit inside the circular display (no crop, no warp).
 *
 * Classic/Vintage Arc-Icon Framebuffer profiles ([CLASSIC_ARC_T7] for Tama-Go & Friends,
 * [CLASSIC_ARC_MONSTER] for Tamagotchi Monster):
 *  - Renders an unwarped, aspect-preserved center gameplay screen maximized inside the round
 *    safe area, with top and bottom status icons arranged cleanly along the top/bottom arcs.
 */
object CircularColorLcdRenderer {
    const val MODE_CROPPED = "cropped"
    const val MODE_WRAP = "wrap"
    const val MODE_FIT = "fit"

    const val CLASSIC_ARC_T7 = "t7"
    const val CLASSIC_ARC_MONSTER = "monster"

    const val MESH_DIVS = 24

    fun normalizeMode(mode: String?): String = when (mode) {
        MODE_CROPPED, MODE_WRAP, MODE_FIT -> mode
        else -> MODE_CROPPED
    }

    fun displayLabel(mode: String?): String = when (normalizeMode(mode)) {
        MODE_CROPPED -> "Full Screen (Cropped)"
        MODE_WRAP -> "Full Screen (Wrap)"
        MODE_FIT -> "Fit (Inscribed)"
        else -> "Full Screen (Cropped)"
    }

    fun nextMode(current: String?): String = when (normalizeMode(current)) {
        MODE_CROPPED -> MODE_WRAP
        MODE_WRAP -> MODE_FIT
        else -> MODE_CROPPED
    }

    /**
     * Maps normalized square coordinates `(u, v) in [-1, 1]^2` onto the unit disk using the
     * Fernandez-Guasti / Elliptical Grid squircle mapping:
     *   `x = u * sqrt(1 - v^2 / 2)`
     *   `y = v * sqrt(1 - u^2 / 2)`
     *
     * Every point along the perimeter (`|u| == 1` or `|v| == 1`), including all 4 corners,
     * lands at exact Euclidean radius `1.0` while preserving center proportions cleanly.
     */
    fun mapSquareToUnitCircle(u: Float, v: Float): Pair<Float, Float> {
        val uc = u.coerceIn(-1f, 1f)
        val vc = v.coerceIn(-1f, 1f)
        val x = uc * sqrt((1.0 - 0.5 * vc * vc).coerceAtLeast(0.0)).toFloat()
        val y = vc * sqrt((1.0 - 0.5 * uc * uc).coerceAtLeast(0.0)).toFloat()
        return x to y
    }

    /**
     * Builds a `(meshDivs + 1) * (meshDivs + 1) * 2` vertex array suitable for
     * [Canvas.drawBitmapMesh] wrapping the entire bitmap onto the full circle centered in `(width, height)`.
     */
    fun buildCircularWrapMesh(
        width: Float,
        height: Float,
        meshDivs: Int = MESH_DIVS,
        radiusScale: Float = 1.0f
    ): FloatArray {
        val cols = meshDivs + 1
        val rows = meshDivs + 1
        val verts = FloatArray(cols * rows * 2)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = min(width, height) * 0.5f * radiusScale
        var idx = 0
        for (iy in 0..meshDivs) {
            val v = (2f * iy / meshDivs) - 1f
            for (ix in 0..meshDivs) {
                val u = (2f * ix / meshDivs) - 1f
                val (nx, ny) = mapSquareToUnitCircle(u, v)
                verts[idx++] = cx + r * nx
                verts[idx++] = cy + r * ny
            }
        }
        return verts
    }

    /**
     * Computes the destination rectangle for [MODE_CROPPED] (center-crop fill) or [MODE_FIT] (inscribed).
     */
    fun computeDestRect(
        canvasW: Float,
        canvasH: Float,
        bmpW: Int,
        bmpH: Int,
        mode: String,
        outRect: RectF
    ): RectF {
        val bw = bmpW.coerceAtLeast(1).toFloat()
        val bh = bmpH.coerceAtLeast(1).toFloat()
        when (normalizeMode(mode)) {
            MODE_CROPPED -> {
                val scale = max(canvasW / bw, canvasH / bh)
                val drawW = bw * scale
                val drawH = bh * scale
                val left = (canvasW - drawW) * 0.5f
                val top = (canvasH - drawH) * 0.5f
                outRect.set(left, top, left + drawW, top + drawH)
            }
            else -> {
                // Inscribed square inside the circular display (1 / sqrt(2) ~= 0.7071)
                val side = min(canvasW, canvasH) * 0.7071f
                val aspect = bw / bh
                val drawW: Float
                val drawH: Float
                if (aspect >= 1f) {
                    drawW = side
                    drawH = side / aspect
                } else {
                    drawH = side
                    drawW = side * aspect
                }
                val left = (canvasW - drawW) * 0.5f
                val top = (canvasH - drawH) * 0.5f
                outRect.set(left, top, left + drawW, top + drawH)
            }
        }
        return outRect
    }

    /**
     * Draws [bitmap] onto [canvas] in `(width, height)` using [mode], reusing [cachedMesh] when
     * dimensions match in [MODE_WRAP]. Returns the active wrap mesh for optional caller caching.
     */
    fun drawColorLcd(
        canvas: Canvas,
        bitmap: Bitmap,
        width: Float,
        height: Float,
        mode: String,
        crispPaint: Paint,
        wrapPaint: Paint,
        scratchRect: RectF,
        cachedMesh: FloatArray? = null
    ): FloatArray? {
        if (width <= 0f || height <= 0f || bitmap.isRecycled) return cachedMesh
        return when (normalizeMode(mode)) {
            MODE_WRAP -> {
                val expectedLen = (MESH_DIVS + 1) * (MESH_DIVS + 1) * 2
                val mesh = if (cachedMesh != null && cachedMesh.size == expectedLen) {
                    cachedMesh
                } else {
                    buildCircularWrapMesh(width, height, MESH_DIVS)
                }
                canvas.drawBitmapMesh(bitmap, MESH_DIVS, MESH_DIVS, mesh, 0, null, 0, wrapPaint)
                mesh
            }
            else -> {
                computeDestRect(width, height, bitmap.width, bitmap.height, mode, scratchRect)
                canvas.drawBitmap(bitmap, null, scratchRect, crispPaint)
                cachedMesh
            }
        }
    }

    /**
     * Renders a classic/vintage framebuffer handheld ([CLASSIC_ARC_T7] for Tama-Go & Friends,
     * [CLASSIC_ARC_MONSTER] for Tamagotchi Monster) onto a circular Wear OS display:
     *  - Never applies circular wrap or edge crop distortion.
     *  - When [arcIcons] is true, splits the source frame into its unwarped center gameplay LCD
     *    plus top and bottom status icon rows arranged along the top and bottom circular arcs.
     *  - When [arcIcons] is false, renders cleanly inscribed ([MODE_FIT]).
     */
    fun drawClassicArcFrame(
        canvas: Canvas,
        bitmap: Bitmap,
        width: Float,
        height: Float,
        profile: String,
        arcIcons: Boolean,
        crispPaint: Paint,
        iconPaint: Paint,
        scratchSrc: Rect,
        scratchDst: RectF
    ) {
        if (width <= 0f || height <= 0f || bitmap.isRecycled) return
        val bw = bitmap.width.coerceAtLeast(1)
        val bh = bitmap.height.coerceAtLeast(1)

        if (!arcIcons) {
            computeDestRect(width, height, bw, bh, MODE_FIT, scratchDst)
            canvas.drawBitmap(bitmap, null, scratchDst, crispPaint)
            return
        }

        val isMonster = profile == CLASSIC_ARC_MONSTER
        val iconCountPerRow = if (isMonster) 4 else 5
        val topStripEndY = if (isMonster) (bh / 4).coerceAtLeast(1) else ((bh * 64) / 288).coerceAtLeast(1)
        val botStripStartY = if (isMonster) ((bh * 3) / 4).coerceAtMost(bh - 1) else ((bh * 223) / 288).coerceAtMost(bh - 1)
        val playTopY = if (isMonster) topStripEndY else ((bh * 65) / 288).coerceIn(topStripEndY, botStripStartY - 1)
        val playBotY = if (isMonster) botStripStartY else ((bh * 222) / 288).coerceIn(playTopY + 1, botStripStartY)

        // Authentic background fill matching the classic LCD / backdrop color
        val bgColor = if (isMonster) {
            0xFF0E0E14.toInt()
        } else {
            runCatching { bitmap.getPixel(0, (playTopY + 1).coerceIn(0, bh - 1)) }.getOrDefault(0xFFC8D2B8.toInt())
        }
        canvas.drawColor(bgColor)

        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.5f

        // 1. Unwarped center gameplay LCD sized cleanly to the full circular chord between top & bottom icon arcs
        val playW = bw.toFloat()
        val playH = (playBotY - playTopY).coerceAtLeast(1).toFloat()
        val aspect = playW / playH
        val maxPlayH = radius * 1.12f
        val maxPlayW = radius * 1.88f
        var drawW = maxPlayW
        var drawH = drawW / aspect
        if (drawH > maxPlayH) {
            drawH = maxPlayH
            drawW = drawH * aspect
        }
        // Keep all 4 corners inside the circle radius with clean breathing room for the bezel
        val cornerHalfDiag = sqrt((drawW * 0.5f) * (drawW * 0.5f) + (drawH * 0.5f) * (drawH * 0.5f))
        val safeRadius = radius * 0.96f
        if (cornerHalfDiag > safeRadius && cornerHalfDiag > 1f) {
            val shrink = safeRadius / cornerHalfDiag
            drawW *= shrink
            drawH *= shrink
        }
        scratchSrc.set(0, playTopY, bw, playBotY)
        scratchDst.set(cx - drawW * 0.5f, cy - drawH * 0.5f, cx + drawW * 0.5f, cy + drawH * 0.5f)
        canvas.drawBitmap(bitmap, scratchSrc, scratchDst, crispPaint)

        // 2. Top & bottom status icons arranged along the true circular display edges
        val iconSize = (radius * (if (isMonster) 0.27f else 0.24f)).coerceIn(20f, radius * 0.34f)
        val iconRadius = radius - iconSize * 0.62f
        val maxArcHalfDeg = if (isMonster) 44f else 50f

        for (row in 0..1) {
            val srcY0 = if (row == 0) 0 else botStripStartY
            val srcY1 = if (row == 0) topStripEndY else bh
            for (slot in 0 until iconCountPerRow) {
                val frac = if (iconCountPerRow > 1) {
                    (slot.toFloat() / (iconCountPerRow - 1).toFloat()) * 2f - 1f
                } else {
                    0f
                }
                val offsetDeg = frac * maxArcHalfDeg
                val angleDeg = if (row == 0) (-90f + offsetDeg) else (90f - offsetDeg)
                val rad = Math.toRadians(angleDeg.toDouble())
                val ix = cx + (iconRadius * cos(rad)).toFloat()
                val iy = cy + (iconRadius * sin(rad)).toFloat()
                val srcX0 = (slot * bw) / iconCountPerRow
                val srcX1 = ((slot + 1) * bw) / iconCountPerRow
                scratchSrc.set(srcX0, srcY0, srcX1.coerceAtLeast(srcX0 + 1), srcY1.coerceAtLeast(srcY0 + 1))

                canvas.save()
                canvas.translate(ix, iy)
                val rotDeg = if (row == 0) offsetDeg * 0.75f else -offsetDeg * 0.75f
                canvas.rotate(rotDeg)
                val half = iconSize * 0.5f
                scratchDst.set(-half, -half, half, half)
                canvas.drawBitmap(bitmap, scratchSrc, scratchDst, iconPaint)
                canvas.restore()
            }
        }
    }
}
