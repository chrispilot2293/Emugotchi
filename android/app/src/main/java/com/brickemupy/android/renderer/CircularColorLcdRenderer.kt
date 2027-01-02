package com.brickemupy.android.renderer

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared circular display renderer for Wear OS (App & Watch Face).
 *
 * Newer Color Tamagotchi (4U / 4U+ / M!x / ON / Meets / Some / Pix / Smart / Paradise / Digimon Color) modes:
 *  - [MODE_CROPPED]: True full-screen edge-to-edge center crop (fills 100% of circular display).
 *  - [MODE_EDGE_FILL]: Intelligent zero-crop, zero-warp circular edge extension — draws the full
 *    inscribed game screen 100% crisp and undistorted in the center while seamlessly extending the
 *    live frame's border pixels out to the circular watch rim via a GPU `CLAMP` shader.
 *  - [MODE_WRAP]: Smooth quartic edge-pull wrap (`m^4`) that keeps the inner ~70%x70% nearly flat
 *    (< 2% deviation, zero barrel crease) and gently curves only the outermost edge pixels onto the
 *    circular bezel radius.
 *  - [MODE_FIT]: Inscribed square fit inside the circular display (no crop, no warp).
 *
 * Arc-Icon Framebuffer profiles:
 *  - [CLASSIC_ARC_COLOR_LEGACY]: +C, Hexagontchi, iD, iD Melody, iD L, P's (5+5 icons around circular
 *    bezel with clean 27px/28px crop to eliminate icon border bleed and medium non-intruding icons).
 *  - [CLASSIC_ARC_TAMAGO]: TamaTown Tama-Go (5+5 monochrome arc icons).
 *  - [CLASSIC_ARC_FRIENDS]: Tamagotchi Friends (5+5 clean monochrome arc icons with the pastel
 *    scalloped-heart icon background stripped in both Standalone and Phone Mirror modes).
 *  - [CLASSIC_ARC_MONSTER]: Tamagotchi Monster (4+4 clean black arc icons with bevel/corner boxes
 *    stripped cleanly onto solid `#FEC4C3` Monster pink).
 */
object CircularColorLcdRenderer {
    const val MODE_CROPPED = "cropped"
    const val MODE_EDGE_FILL = "edge_fill"
    const val MODE_WRAP = "wrap"
    const val MODE_CONVEX_WRAP = "convex_wrap"
    const val MODE_CONCAVE_WRAP = "concave_wrap"
    const val MODE_FIT = "fit"

    const val CLASSIC_ARC_TAMAGO = "t7"
    const val CLASSIC_ARC_T7 = CLASSIC_ARC_TAMAGO
    const val CLASSIC_ARC_FRIENDS = "friends"
    const val CLASSIC_ARC_MONSTER = "monster"
    const val CLASSIC_ARC_COLOR_LEGACY = "color_legacy"

    const val MESH_DIVS = 32
    private const val WRAP_CENTER_SCALE = 0.78f
    private const val MONSTER_PINK_FALLBACK = 0xFFFEC4C3.toInt()

    // Reusable scratch buffers for stripping Friends & Monster icon borders (zero per-frame GC).
    // IMPORTANT: Keep separate top & bottom Bitmaps because hardware-accelerated Android Canvas
    // defers rasterization until after onDraw() returns — mutating one Bitmap for row 1 overwrites row 0!
    private val stripScratchLock = Any()
    private var cleanStripTopBmp: Bitmap? = null
    private var cleanStripBotBmp: Bitmap? = null
    private var cleanStripPx: IntArray = IntArray(0)

    // Reusable paints & matrix for GPU Edge Fill backdrop
    private val edgeFillLock = Any()
    private val edgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edgeFillMatrix = Matrix()
    private val edgeVignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedVignetteSize: Float = -1f

    fun normalizeMode(mode: String?): String = when (mode) {
        MODE_CROPPED, MODE_EDGE_FILL, MODE_WRAP, MODE_CONVEX_WRAP, MODE_CONCAVE_WRAP, MODE_FIT -> mode
        else -> MODE_CROPPED
    }

    fun isMeshWrapMode(mode: String?): Boolean = when (normalizeMode(mode)) {
        MODE_WRAP, MODE_CONVEX_WRAP, MODE_CONCAVE_WRAP -> true
        else -> false
    }

    fun displayLabel(mode: String?): String = when (normalizeMode(mode)) {
        MODE_CROPPED -> "Full Screen (Cropped)"
        MODE_EDGE_FILL -> "Full Screen (Edge Fill)"
        MODE_WRAP -> "Full Screen (Wrap)"
        MODE_CONVEX_WRAP -> "Full Screen (Convex Wrap)"
        MODE_CONCAVE_WRAP -> "Full Screen (Concave Wrap)"
        MODE_FIT -> "Fit (Inscribed)"
        else -> "Full Screen (Cropped)"
    }

    fun nextMode(current: String?): String = when (normalizeMode(current)) {
        MODE_CROPPED -> MODE_EDGE_FILL
        MODE_EDGE_FILL -> MODE_WRAP
        MODE_WRAP -> MODE_CONVEX_WRAP
        MODE_CONVEX_WRAP -> MODE_CONCAVE_WRAP
        MODE_CONCAVE_WRAP -> MODE_FIT
        else -> MODE_CROPPED
    }

    /**
     * Maps square coordinates `(u, v) in [-1, 1]^2` onto the unit disk using the selected wrap profile:
     *  - [MODE_WRAP]: Crease-free quartic edge-pull (`m^4`), keeping center flat (<2% deviation).
     *  - [MODE_CONVEX_WRAP]: Spherical dome projection bulging outward in the center (`1.32 - 0.32 * d^2`)
     *    like a convex watch crystal while curving outer edges cleanly onto radius `1.0`.
     *  - [MODE_CONCAVE_WRAP]: Curved dish/visor projection recessing the center (`0.74 + 0.26 * d^2`)
     *    and curving perimeter pixels inward around the circular watch bezel.
     */
    fun mapSquareToUnitCircle(u: Float, v: Float, mode: String = MODE_WRAP): Pair<Float, Float> {
        val uc = u.coerceIn(-1f, 1f)
        val vc = v.coerceIn(-1f, 1f)
        val m = max(abs(uc), abs(vc))
        if (m <= 1e-6f) return 0f to 0f
        val r = hypot(uc.toDouble(), vc.toDouble()).toFloat().coerceAtLeast(1e-6f)
        val m2 = m * m
        val w = m2 * m2
        val baseScale = (1f - w) * WRAP_CENTER_SCALE + w * (m / r)
        val bx = uc * baseScale
        val by = vc * baseScale
        val normMode = normalizeMode(mode)
        if (normMode == MODE_WRAP) {
            return bx to by
        }
        val d2 = (bx * bx + by * by).coerceIn(0f, 1f)
        val radialScale = when (normMode) {
            MODE_CONVEX_WRAP -> 1.32f - 0.32f * d2
            MODE_CONCAVE_WRAP -> 0.74f + 0.26f * d2
            else -> 1f
        }
        return (bx * radialScale) to (by * radialScale)
    }

    /**
     * Builds a `(meshDivs + 1) * (meshDivs + 1) * 2` vertex array suitable for
     * [Canvas.drawBitmapMesh] wrapping the entire bitmap onto the full circle centered in `(width, height)`.
     */
    fun buildCircularWrapMesh(
        width: Float,
        height: Float,
        meshDivs: Int = MESH_DIVS,
        radiusScale: Float = 1.0f,
        mode: String = MODE_WRAP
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
                val (nx, ny) = mapSquareToUnitCircle(u, v, mode)
                verts[idx++] = cx + r * nx
                verts[idx++] = cy + r * ny
            }
        }
        return verts
    }

    /**
     * Computes the destination rectangle for [MODE_CROPPED], [MODE_EDGE_FILL], or [MODE_FIT].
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
            MODE_EDGE_FILL -> {
                // Slightly larger inscribed display (~73.5% diameter) — 100% uncropped & unwarped
                val side = min(canvasW, canvasH) * 0.735f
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
     * dimensions and wrap mode match in [MODE_WRAP] / [MODE_CONVEX_WRAP] / [MODE_CONCAVE_WRAP].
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
        val norm = normalizeMode(mode)
        return when (norm) {
            MODE_WRAP, MODE_CONVEX_WRAP, MODE_CONCAVE_WRAP -> {
                val expectedLen = (MESH_DIVS + 1) * (MESH_DIVS + 1) * 2
                val mesh = if (cachedMesh != null && cachedMesh.size == expectedLen) {
                    cachedMesh
                } else {
                    buildCircularWrapMesh(width, height, MESH_DIVS, mode = norm)
                }
                canvas.drawBitmapMesh(bitmap, MESH_DIVS, MESH_DIVS, mesh, 0, null, 0, wrapPaint)
                mesh
            }
            MODE_EDGE_FILL -> {
                computeDestRect(width, height, bitmap.width, bitmap.height, MODE_EDGE_FILL, scratchRect)
                val bw = bitmap.width.coerceAtLeast(1).toFloat()
                val bh = bitmap.height.coerceAtLeast(1).toFloat()
                val cx = width * 0.5f
                val cy = height * 0.5f
                val radius = min(width, height) * 0.5f
                synchronized(edgeFillLock) {
                    // Inset sampling by 2 px from raw border so 1 px menu frames don't smear across the bezel
                    val insetX = min(2f, bw * 0.025f)
                    val insetY = min(2f, bh * 0.025f)
                    val srcW = (bw - insetX * 2f).coerceAtLeast(1f)
                    val srcH = (bh - insetY * 2f).coerceAtLeast(1f)
                    edgeFillMatrix.reset()
                    edgeFillMatrix.postTranslate(-insetX, -insetY)
                    edgeFillMatrix.postScale(scratchRect.width() / srcW, scratchRect.height() / srcH)
                    edgeFillMatrix.postTranslate(scratchRect.left, scratchRect.top)
                    val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    shader.setLocalMatrix(edgeFillMatrix)
                    edgeFillPaint.shader = shader
                    canvas.drawCircle(cx, cy, radius, edgeFillPaint)
                    edgeFillPaint.shader = null

                    // Subtle rim vignette gives depth outside the crisp gameplay LCD without darkening the center
                    if (cachedVignetteSize != radius) {
                        cachedVignetteSize = radius
                        edgeVignettePaint.shader = RadialGradient(
                            cx,
                            cy,
                            radius.coerceAtLeast(1f),
                            intArrayOf(0x00000000, 0x00000000, 0x28000000),
                            floatArrayOf(0f, 0.72f, 1.0f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(cx, cy, radius, edgeVignettePaint)
                }
                // Crisp, 100% uncropped & unwarped gameplay LCD on top
                canvas.drawBitmap(bitmap, null, scratchRect, crispPaint)
                cachedMesh
            }
            else -> {
                computeDestRect(width, height, bitmap.width, bitmap.height, mode, scratchRect)
                canvas.drawBitmap(bitmap, null, scratchRect, crispPaint)
                cachedMesh
            }
        }
    }

    private fun obtainCleanStripBitmap(rowIndex: Int, w: Int, h: Int): Bitmap {
        var out = if (rowIndex == 0) cleanStripTopBmp else cleanStripBotBmp
        if (out == null || out.isRecycled || out.width != w || out.height != h) {
            out?.recycle()
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (rowIndex == 0) {
                cleanStripTopBmp = out
            } else {
                cleanStripBotBmp = out
            }
        }
        return out
    }

    /**
     * Strips the pastel scalloped-heart background from a Tamagotchi Friends icon strip so clean
     * monochrome dark icon pixels render directly over [bgColor] (works in both Standalone & Mirror!).
     */
    private fun extractCleanFriendsStrip(
        source: Bitmap,
        srcY0: Int,
        srcY1: Int,
        bgColor: Int,
        rowIndex: Int
    ): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = (srcY1 - srcY0).coerceAtLeast(1)
        val total = w * h
        if (cleanStripPx.size < total) {
            cleanStripPx = IntArray(total)
        }
        val px = cleanStripPx
        source.getPixels(px, 0, w, 0, srcY0, w, h)

        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        val inkR = 26
        val inkG = 34
        val inkB = 26

        for (i in 0 until total) {
            val c = px[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val luma = (r * 77 + g * 150 + b * 29) ushr 8
            if (luma >= 152) {
                px[i] = bgColor
            } else {
                val inkWeight = ((152 - luma).coerceIn(0, 112) * 255) / 112
                val inv = 255 - inkWeight
                val or = (bgR * inv + inkR * inkWeight) ushr 8
                val og = (bgG * inv + inkG * inkWeight) ushr 8
                val ob = (bgB * inv + inkB * inkWeight) ushr 8
                px[i] = (0xFF shl 24) or (or shl 16) or (og shl 8) or ob
            }
        }

        val out = obtainCleanStripBitmap(rowIndex, w, h)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Cleans a Tamagotchi Monster icon strip so ONLY the thin outer 3D box bevels and 4 tiny black
     * corner triangles are stripped away, preserving 100% of active dark Monster icons cleanly over
     * [bgColor] (`#FEC4C3`) in both Standalone and Phone Mirror modes.
     */
    internal fun extractCleanMonsterStrip(
        source: Bitmap,
        srcY0: Int,
        srcY1: Int,
        bgColor: Int,
        rowIndex: Int
    ): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = (srcY1 - srcY0).coerceAtLeast(1)
        val total = w * h
        if (cleanStripPx.size < total) {
            cleanStripPx = IntArray(total)
        }
        val px = cleanStripPx
        source.getPixels(px, 0, w, 0, srcY0, w, h)

        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        // Surgical outer border trim (~6-7%) + corner triangle cut removes bevels & black corners
        // without clipping active icon strokes (fork/knife plate & devil horns reach ~8% from edge).
        val tileW = (w / 4).coerceAtLeast(1)
        val padX = max(1, (tileW * 7) / 100)
        val padY = max(1, (h * 7) / 100)
        val cornerCut = max(2, (min(tileW, h) * 16) / 100)

        for (y in 0 until h) {
            val rowOff = y * w
            val inYBorder = y < padY || y >= (h - padY)
            val dyTop = y
            val dyBot = (h - 1) - y
            val minDy = if (dyTop < dyBot) dyTop else dyBot
            for (x in 0 until w) {
                val tx = x % tileW
                if (inYBorder || tx < padX || tx >= (tileW - padX)) {
                    px[rowOff + x] = bgColor
                    continue
                }
                val dxLeft = tx
                val dxRight = (tileW - 1) - tx
                val minDx = if (dxLeft < dxRight) dxLeft else dxRight
                if (minDx + minDy < cornerCut) {
                    px[rowOff + x] = bgColor
                    continue
                }
                val c = px[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = (r * 77 + g * 150 + b * 29) ushr 8
                // Strip bright pink/grey bevel interior while preserving dark & anti-aliased icon ink
                val isPinkBg = r >= 198 && g >= 136 && b >= 136
                if (luma >= 146 || isPinkBg) {
                    px[rowOff + x] = bgColor
                } else {
                    val inkWeight = ((146 - luma).coerceIn(0, 108) * 255) / 108
                    val inv = 255 - inkWeight
                    val or = (bgR * inv + 14 * inkWeight) ushr 8
                    val og = (bgG * inv + 12 * inkWeight) ushr 8
                    val ob = (bgB * inv + 16 * inkWeight) ushr 8
                    px[rowOff + x] = (0xFF shl 24) or (or shl 16) or (og shl 8) or ob
                }
            }
        }

        val out = obtainCleanStripBitmap(rowIndex, w, h)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Renders an arc-icon framebuffer handheld ([CLASSIC_ARC_COLOR_LEGACY] for +C..P's,
     * [CLASSIC_ARC_TAMAGO] for Tama-Go, [CLASSIC_ARC_FRIENDS] for Friends,
     * [CLASSIC_ARC_MONSTER] for Tamagotchi Monster) onto a circular Wear OS display:
     *  - Keeps the center gameplay screen completely unwarped with collision avoidance so arc icons
     *    NEVER intrude into the gameplay area.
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
        val isColorLegacy = profile == CLASSIC_ARC_COLOR_LEGACY
        val isFriends = profile == CLASSIC_ARC_FRIENDS
        val iconCountPerRow = if (isMonster) 4 else 5

        // Exact source strip bounds per hardware model
        val topStripEndY: Int
        val botStripStartY: Int
        val playTopY: Int
        val playBotY: Int
        when {
            isMonster -> {
                topStripEndY = (bh / 4).coerceAtLeast(1)
                botStripStartY = ((bh * 3) / 4).coerceAtMost(bh - 1)
                playTopY = topStripEndY
                playBotY = botStripStartY
            }
            isColorLegacy -> {
                // +C, Hexagontchi, iD, iD L, P's (128x128): full 27px top/bottom icon strips;
                // trim 1 extra px on center room (28..100) so zero icon edge peeks onto the gameplay display!
                topStripEndY = ((bh * 27) / 128).coerceAtLeast(1)
                botStripStartY = ((bh * 101) / 128).coerceAtMost(bh - 1)
                playTopY = ((bh * 28) / 128).coerceIn(topStripEndY, botStripStartY - 1)
                playBotY = ((bh * 100) / 128).coerceIn(playTopY + 1, botStripStartY)
            }
            else -> {
                // Tama-Go & Friends (288px tall composite): 64px top icons, 157px gameplay, 65px bottom icons
                topStripEndY = ((bh * 64) / 288).coerceAtLeast(1)
                botStripStartY = ((bh * 223) / 288).coerceAtMost(bh - 1)
                playTopY = ((bh * 65) / 288).coerceIn(topStripEndY, botStripStartY - 1)
                playBotY = ((bh * 222) / 288).coerceIn(playTopY + 1, botStripStartY)
            }
        }

        // Authentic bezel background fill per model
        val bgColor = when {
            isMonster -> {
                // Sample interior of top-left tile ONLY if it is clean bright pastel pink; otherwise exact #FEC4C3
                val sampled = runCatching {
                    bitmap.getPixel((bw / 8).coerceIn(0, bw - 1), (topStripEndY / 2).coerceIn(0, bh - 1))
                }.getOrDefault(MONSTER_PINK_FALLBACK)
                val sr = Color.red(sampled)
                val sg = Color.green(sampled)
                val sb = Color.blue(sampled)
                if (sr >= 225 && sg >= 175 && sb >= 175 && (sr - sb) in 0..65) sampled else MONSTER_PINK_FALLBACK
            }
            isColorLegacy -> {
                // Blend bezel cleanly with the +C..P's top icon bar outer corner color
                runCatching {
                    bitmap.getPixel(1.coerceAtMost(bw - 1), 1.coerceAtMost(topStripEndY - 1))
                }.getOrDefault(0xFF141820.toInt())
            }
            else -> {
                // Classic monochrome LCD ground (Tama-Go & Friends)
                val p1 = runCatching { bitmap.getPixel(0, (playTopY + 1).coerceIn(0, bh - 1)) }.getOrDefault(0xFFC8D2B8.toInt())
                val l1 = (Color.red(p1) * 77 + Color.green(p1) * 150 + Color.blue(p1) * 29) ushr 8
                if (l1 >= 120) p1 else 0xFFC8D2B8.toInt()
            }
        }
        canvas.drawColor(bgColor)

        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.5f

        // 1. Pre-compute top & bottom arc icon placements so we can guarantee ZERO overlap with center LCD
        val iconSize = when {
            isMonster -> (radius * 0.25f).coerceIn(18f, radius * 0.31f)
            isColorLegacy -> (radius * 0.215f).coerceIn(18f, radius * 0.265f)
            else -> (radius * 0.225f).coerceIn(18f, radius * 0.29f)
        }
        val iconRadius = when {
            isColorLegacy -> radius - iconSize * 0.55f
            else -> radius - iconSize * 0.60f
        }
        val maxArcHalfDeg = when {
            isMonster -> 42f
            isColorLegacy -> 46f
            else -> 48f
        }
        val halfIcon = iconSize * 0.5f
        val iconCountTotal = iconCountPerRow * 2
        val iconXs = FloatArray(iconCountTotal)
        val iconYs = FloatArray(iconCountTotal)
        val iconRots = FloatArray(iconCountTotal)
        var pIdx = 0
        for (row in 0..1) {
            for (slot in 0 until iconCountPerRow) {
                val frac = if (iconCountPerRow > 1) {
                    (slot.toFloat() / (iconCountPerRow - 1).toFloat()) * 2f - 1f
                } else {
                    0f
                }
                val offsetDeg = frac * maxArcHalfDeg
                val angleDeg = if (row == 0) (-90f + offsetDeg) else (90f - offsetDeg)
                val rad = Math.toRadians(angleDeg.toDouble())
                iconXs[pIdx] = cx + (iconRadius * cos(rad)).toFloat()
                iconYs[pIdx] = cy + (iconRadius * sin(rad)).toFloat()
                iconRots[pIdx] = if (row == 0) offsetDeg * 0.72f else -offsetDeg * 0.72f
                pIdx++
            }
        }

        // 2. Unwarped center gameplay LCD sized cleanly inside the circular chord with collision avoidance
        val playW = bw.toFloat()
        val playH = (playBotY - playTopY).coerceAtLeast(1).toFloat()
        val aspect = playW / playH
        val maxPlayH = radius * (if (isColorLegacy) 1.14f else 1.12f)
        val maxPlayW = radius * 1.88f
        var drawW = maxPlayW
        var drawH = drawW / aspect
        if (drawH > maxPlayH) {
            drawH = maxPlayH
            drawW = drawH * aspect
        }
        val cornerHalfDiag = sqrt((drawW * 0.5f) * (drawW * 0.5f) + (drawH * 0.5f) * (drawH * 0.5f))
        val safeRadius = radius * 0.96f
        if (cornerHalfDiag > safeRadius && cornerHalfDiag > 1f) {
            val shrink = safeRadius / cornerHalfDiag
            drawW *= shrink
            drawH *= shrink
        }

        // Shrink center gameplay rect if any corner approaches any arc icon tile (zero intrusion!)
        val iconGap = radius * (if (isColorLegacy) 0.024f else 0.020f)
        val effectiveIconHalf = halfIcon * 0.94f + iconGap
        for (attempt in 0 until 8) {
            val l = cx - drawW * 0.5f
            val t = cy - drawH * 0.5f
            val r = cx + drawW * 0.5f
            val b = cy + drawH * 0.5f
            var collides = false
            for (k in 0 until iconCountTotal) {
                if (l < iconXs[k] + effectiveIconHalf &&
                    r > iconXs[k] - effectiveIconHalf &&
                    t < iconYs[k] + effectiveIconHalf &&
                    b > iconYs[k] - effectiveIconHalf
                ) {
                    collides = true
                    break
                }
            }
            if (!collides) break
            drawW *= 0.955f
            drawH *= 0.955f
        }

        scratchSrc.set(0, playTopY, bw, playBotY)
        scratchDst.set(cx - drawW * 0.5f, cy - drawH * 0.5f, cx + drawW * 0.5f, cy + drawH * 0.5f)
        canvas.drawBitmap(bitmap, scratchSrc, scratchDst, crispPaint)

        // 3. Draw top & bottom status icons curved cleanly along the outer circular edge
        synchronized(stripScratchLock) {
            pIdx = 0
            for (row in 0..1) {
                val srcY0 = if (row == 0) 0 else botStripStartY
                val srcY1 = if (row == 0) topStripEndY else bh
                val stripBmp: Bitmap
                val drawSrcY0: Int
                val drawSrcY1: Int
                when {
                    isFriends -> {
                        stripBmp = extractCleanFriendsStrip(bitmap, srcY0, srcY1, bgColor, row)
                        drawSrcY0 = 0
                        drawSrcY1 = stripBmp.height
                    }
                    isMonster -> {
                        stripBmp = extractCleanMonsterStrip(bitmap, srcY0, srcY1, bgColor, row)
                        drawSrcY0 = 0
                        drawSrcY1 = stripBmp.height
                    }
                    else -> {
                        stripBmp = bitmap
                        drawSrcY0 = srcY0
                        drawSrcY1 = srcY1
                    }
                }
                for (slot in 0 until iconCountPerRow) {
                    val ix = iconXs[pIdx]
                    val iy = iconYs[pIdx]
                    val rotDeg = iconRots[pIdx]
                    pIdx++
                    val srcX0 = (slot * bw) / iconCountPerRow
                    val srcX1 = ((slot + 1) * bw) / iconCountPerRow
                    scratchSrc.set(srcX0, drawSrcY0, srcX1.coerceAtLeast(srcX0 + 1), drawSrcY1.coerceAtLeast(drawSrcY0 + 1))

                    canvas.save()
                    canvas.translate(ix, iy)
                    canvas.rotate(rotDeg)
                    scratchDst.set(-halfIcon, -halfIcon, halfIcon, halfIcon)
                    canvas.drawBitmap(stripBmp, scratchSrc, scratchDst, iconPaint)
                    canvas.restore()
                }
            }
        }
    }
}


