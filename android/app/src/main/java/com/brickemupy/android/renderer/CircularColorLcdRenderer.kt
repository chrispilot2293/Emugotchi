package com.brickemupy.android.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
 *  - [MODE_WRAP]: Edge-only circular wrap — keeps the inner ~68%x68% display completely flat and
 *    undistorted (1:1 straight pixels) and smoothly curves ONLY the outermost edge pixels onto the
 *    circular bezel radius so zero edge/corner pixels are cut off without warping the center.
 *  - [MODE_FIT]: Inscribed square fit inside the circular display (no crop, no warp).
 *
 * Arc-Icon Framebuffer profiles:
 *  - [CLASSIC_ARC_COLOR_LEGACY]: +C, Hexagontchi, iD, iD Melody, iD L, P's (5+5 icons around circular
 *    bezel with compact non-intruding icon sizing and collision-checked center gameplay LCD).
 *  - [CLASSIC_ARC_TAMAGO]: TamaTown Tama-Go (5+5 monochrome arc icons).
 *  - [CLASSIC_ARC_FRIENDS]: Tamagotchi Friends (5+5 clean monochrome arc icons with the pastel
 *    scalloped-heart icon background stripped in both Standalone and Phone Mirror modes).
 *  - [CLASSIC_ARC_MONSTER]: Tamagotchi Monster (4+4 arc icons with color-matched `#FEC4C3` pink bezel).
 */
object CircularColorLcdRenderer {
    const val MODE_CROPPED = "cropped"
    const val MODE_WRAP = "wrap"
    const val MODE_FIT = "fit"

    const val CLASSIC_ARC_TAMAGO = "t7"
    const val CLASSIC_ARC_T7 = CLASSIC_ARC_TAMAGO
    const val CLASSIC_ARC_FRIENDS = "friends"
    const val CLASSIC_ARC_MONSTER = "monster"
    const val CLASSIC_ARC_COLOR_LEGACY = "color_legacy"

    const val MESH_DIVS = 32
    private const val INNER_FLAT_LIMIT = 0.68f
    private const val INNER_FLAT_SCALE = 0.84f
    private const val MONSTER_PINK_FALLBACK = 0xFFFEC4C3.toInt()

    // Reusable tiny scratch buffers for stripping Friends scalloped-heart icon strips (zero per-frame GC)
    private val friendsScratchLock = Any()
    private var friendsStripBmp: Bitmap? = null
    private var friendsStripPx: IntArray = IntArray(0)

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
     * Edge-only circular wrap mapping `(u, v) in [-1, 1]^2` onto the unit disk:
     *  - Inside the central square `max(|u|, |v|) <= 0.68`, pixels remain 100% flat and unwarped
     *    (`x = 0.84 * u`, `y = 0.84 * v`) with crisp straight horizontal/vertical lines.
     *  - Outside `m > 0.68`, a C1 smoothstep blends smoothly to the exact radial circle projection
     *    `(u * m / hypot(u, v), v * m / hypot(u, v))` so every outer border & corner pixel lands
     *    at exact radius `1.0` with strictly monotonic radial spacing and minimal distortion.
     */
    fun mapSquareToUnitCircle(u: Float, v: Float): Pair<Float, Float> {
        val uc = u.coerceIn(-1f, 1f)
        val vc = v.coerceIn(-1f, 1f)
        val m = max(abs(uc), abs(vc))
        val fx = uc * INNER_FLAT_SCALE
        val fy = vc * INNER_FLAT_SCALE
        if (m <= INNER_FLAT_LIMIT || m <= 1e-6f) {
            return fx to fy
        }
        val t = ((m - INNER_FLAT_LIMIT) / (1f - INNER_FLAT_LIMIT)).coerceIn(0f, 1f)
        val w = t * t * (3f - 2f * t)
        val r = hypot(uc.toDouble(), vc.toDouble()).toFloat().coerceAtLeast(1e-6f)
        val cx = uc * (m / r)
        val cy = vc * (m / r)
        return (fx + (cx - fx) * w) to (fy + (cy - fy) * w)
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
     * Strips the pastel scalloped-heart background from a Tamagotchi Friends icon strip so clean
     * monochrome dark icon pixels render directly over [bgColor] (works in both Standalone & Mirror!).
     */
    private fun extractCleanFriendsStrip(
        source: Bitmap,
        srcY0: Int,
        srcY1: Int,
        bgColor: Int
    ): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = (srcY1 - srcY0).coerceAtLeast(1)
        val total = w * h
        if (friendsStripPx.size < total) {
            friendsStripPx = IntArray(total)
        }
        val px = friendsStripPx
        source.getPixels(px, 0, w, 0, srcY0, w, h)

        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        // Authentic dark monochrome Friends LCD ink color
        val inkR = 26
        val inkG = 34
        val inkB = 26

        for (i in 0 until total) {
            val c = px[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            // Every pixel in Tamagotchi_Friends_Icon_Background.svg has luma >= 172; active icons are dark (< 148).
            val luma = (r * 77 + g * 150 + b * 29) ushr 8
            if (luma >= 152) {
                px[i] = bgColor
            } else {
                // Smooth monochrome ink blend removes any pastel pink/blue JPEG fringe around icon edges
                val inkWeight = ((152 - luma).coerceIn(0, 112) * 255) / 112
                val inv = 255 - inkWeight
                val or = (bgR * inv + inkR * inkWeight) ushr 8
                val og = (bgG * inv + inkG * inkWeight) ushr 8
                val ob = (bgB * inv + inkB * inkWeight) ushr 8
                px[i] = (0xFF shl 24) or (or shl 16) or (og shl 8) or ob
            }
        }

        var out = friendsStripBmp
        if (out == null || out.isRecycled || out.width != w || out.height != h) {
            out?.recycle()
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            friendsStripBmp = out
        }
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
                // +C, Hexagontchi, iD, iD L, P's (128x128): 24px top icons, 80px gameplay, 24px bottom icons
                topStripEndY = ((bh * 24) / 128).coerceAtLeast(1)
                botStripStartY = ((bh * 104) / 128).coerceAtMost(bh - 1)
                playTopY = topStripEndY
                playBotY = botStripStartY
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
                // Dynamically match Monster's pink icon backdrop (fallback #FEC4C3)
                val sampled = runCatching {
                    bitmap.getPixel(2.coerceAtMost(bw - 1), 2.coerceAtMost(topStripEndY - 1))
                }.getOrDefault(MONSTER_PINK_FALLBACK)
                val luma = (Color.red(sampled) * 77 + Color.green(sampled) * 150 + Color.blue(sampled) * 29) ushr 8
                if (luma >= 90) sampled else MONSTER_PINK_FALLBACK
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
            isColorLegacy -> (radius * 0.185f).coerceIn(15f, radius * 0.235f)
            else -> (radius * 0.225f).coerceIn(18f, radius * 0.29f)
        }
        val iconRadius = when {
            isColorLegacy -> radius - iconSize * 0.55f
            else -> radius - iconSize * 0.60f
        }
        val maxArcHalfDeg = when {
            isMonster -> 42f
            isColorLegacy -> 43f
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
        val maxPlayH = radius * (if (isColorLegacy) 1.18f else 1.12f)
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
        val iconGap = radius * (if (isColorLegacy) 0.030f else 0.020f)
        val effectiveIconHalf = halfIcon * 0.96f + iconGap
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
        val tilePaint = if (isColorLegacy) iconPaint else iconPaint
        synchronized(friendsScratchLock) {
            pIdx = 0
            for (row in 0..1) {
                val srcY0 = if (row == 0) 0 else botStripStartY
                val srcY1 = if (row == 0) topStripEndY else bh
                val stripBmp: Bitmap
                val drawSrcY0: Int
                val drawSrcY1: Int
                if (isFriends) {
                    stripBmp = extractCleanFriendsStrip(bitmap, srcY0, srcY1, bgColor)
                    drawSrcY0 = 0
                    drawSrcY1 = stripBmp.height
                } else {
                    stripBmp = bitmap
                    drawSrcY0 = srcY0
                    drawSrcY1 = srcY1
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
                    canvas.drawBitmap(stripBmp, scratchSrc, scratchDst, tilePaint)
                    canvas.restore()
                }
            }
        }
    }
}

