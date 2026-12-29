package com.brickemupy.android.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Shared circular display renderer for Color Tamagotchi / M!x / ON / Meets / Paradise on Wear OS.
 * Supports three display modes:
 *  - [MODE_CROPPED]: True full-screen edge-to-edge center crop (fills 100% of circular display).
 *  - [MODE_WRAP]: Full-screen Elliptical Grid (Fernandez-Guasti squircle) mesh warp that wraps
 *    every border and corner pixel smoothly onto the circular screen radius with zero cut-off.
 *  - [MODE_FIT]: Inscribed square fit inside the circular display (no crop, no warp).
 */
object CircularColorLcdRenderer {
    const val MODE_CROPPED = "cropped"
    const val MODE_WRAP = "wrap"
    const val MODE_FIT = "fit"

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
}
