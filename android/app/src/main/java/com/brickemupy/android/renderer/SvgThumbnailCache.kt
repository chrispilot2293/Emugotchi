package com.brickemupy.android.renderer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * In-memory LRU cache that asynchronously renders handheld shell/faceplate SVGs into crisp
 * transparent [ImageBitmap] thumbnails for the tiled Library grid and edition/instance rows.
 *
 * Vintage dot-matrix LCD segments (`id="<byte>_<bit>"`) are dimmed to faint ghost opacity
 * so monochrome shells preview authentically instead of solid black LCD blocks.
 */
object SvgThumbnailCache {
    private val cache = object : LruCache<String, ImageBitmap>(120) {}
    private val inFlightLock = Mutex()
    private val segmentTagRegex = Regex("""(<[a-zA-Z0-9:_-]+[^>]*\bid="\d+_\d+")([^>]*?)(/?>)""")
    private val styleAttrRegex = Regex("""\bstyle="([^"]*)"""")

    fun peek(cacheKey: String): ImageBitmap? = synchronized(cache) { cache.get(cacheKey) }

    suspend fun getOrRender(
        spec: String,
        maxWidthPx: Int = 220,
        maxHeightPx: Int = 260,
        xmlProvider: () -> String?
    ): ImageBitmap? {
        if (spec.isBlank()) return null
        val key = "$spec@${maxWidthPx}x${maxHeightPx}"
        peek(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            peek(key)?.let { return@withContext it }
            val rawXml = xmlProvider() ?: return@withContext null
            val rendered = renderPreviewBitmap(rawXml, maxWidthPx, maxHeightPx) ?: return@withContext null
            inFlightLock.withLock {
                peek(key)?.let { return@withLock it }
                synchronized(cache) { cache.put(key, rendered) }
                rendered
            }
        }
    }

    private fun dimLcdSegmentsForPreview(rawXml: String): String {
        val sanitized = BrickSvgScene.sanitizeSvgXml(rawXml)
        // Only touch SVGs that contain numeric BrickEmuPy segment IDs (e.g. id="16_0")
        if (!sanitized.contains("_0\"") && !sanitized.contains("_1\"") && !sanitized.contains("_3\"")) {
            return sanitized
        }
        return segmentTagRegex.replace(sanitized) { match ->
            val prefix = match.groupValues[1]
            val attrs = match.groupValues[2]
            val close = match.groupValues[3]
            val patchedAttrs = if (styleAttrRegex.containsMatchIn(attrs)) {
                styleAttrRegex.replace(attrs) { st ->
                    val inner = st.groupValues[1].trimEnd(';')
                    """style="$inner;opacity:0.06""""
                }
            } else {
                """$attrs style="opacity:0.06""""
            }
            "$prefix$patchedAttrs$close"
        }
    }

    private fun renderPreviewBitmap(
        rawXml: String,
        maxWidthPx: Int,
        maxHeightPx: Int
    ): ImageBitmap? {
        return runCatching {
            val previewXml = dimLcdSegmentsForPreview(rawXml)
            val svg = SVG.getFromString(previewXml)
            val vb = svg.documentViewBox
            val srcW = when {
                vb != null && vb.width() > 1f -> vb.width()
                svg.documentWidth > 1f -> svg.documentWidth
                else -> 512f
            }
            val srcH = when {
                vb != null && vb.height() > 1f -> vb.height()
                svg.documentHeight > 1f -> svg.documentHeight
                else -> 640f
            }
            if (vb == null) {
                svg.setDocumentViewBox(0f, 0f, srcW, srcH)
            }
            val scale = min(maxWidthPx.toFloat() / srcW, maxHeightPx.toFloat() / srcH)
            val outW = max(16, (srcW * scale).roundToInt())
            val outH = max(16, (srcH * scale).roundToInt())
            svg.setDocumentWidth(outW.toFloat())
            svg.setDocumentHeight(outH.toFloat())

            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            svg.renderToCanvas(canvas)
            bmp.asImageBitmap()
        }.getOrNull()
    }
}
