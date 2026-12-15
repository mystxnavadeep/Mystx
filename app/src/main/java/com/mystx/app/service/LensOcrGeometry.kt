package com.mystx.app.service

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Pixel geometry kept independent of Android so crop transforms can be tested on the JVM. */
internal data class OcrBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal data class OcrCropPlan(
    val source: OcrBounds,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    val offsetX: Int,
    val offsetY: Int
) {
    val scaleX: Double get() = scaledWidth.toDouble() / source.width
    val scaleY: Double get() = scaledHeight.toDouble() / source.height

    /** Clips detector padding, then maps each axis using the dimensions actually drawn. */
    fun toSource(bounds: OcrBounds): OcrBounds? {
        val l = max(bounds.left, offsetX)
        val t = max(bounds.top, offsetY)
        val r = min(bounds.right, offsetX + scaledWidth)
        val b = min(bounds.bottom, offsetY + scaledHeight)
        if (r <= l || b <= t) return null
        return OcrBounds(
            (source.left + floor((l - offsetX) / scaleX).toInt()).coerceIn(source.left, source.right),
            (source.top + floor((t - offsetY) / scaleY).toInt()).coerceIn(source.top, source.bottom),
            (source.left + ceil((r - offsetX) / scaleX).toInt()).coerceIn(source.left, source.right),
            (source.top + ceil((b - offsetY) / scaleY).toInt()).coerceIn(source.top, source.bottom)
        ).takeIf { it.width > 0 && it.height > 0 }
    }
}

internal object LensOcrGeometry {
    const val MAX_LONG_EDGE = 2_200
    const val MAX_INPUT_PIXELS = 3_000_000L
    private const val MIN_DETECTOR_EDGE = 32

    fun plan(
        sourceWidth: Int,
        sourceHeight: Int,
        selection: OcrBounds,
        requestedScale: Double = 1.0
    ): OcrCropPlan {
        require(sourceWidth > 0 && sourceHeight > 0) { "The screenshot is empty." }
        require(requestedScale.isFinite() && requestedScale > 0.0) { "Invalid OCR scale." }
        val clipped = OcrBounds(
            selection.left.coerceIn(0, sourceWidth),
            selection.top.coerceIn(0, sourceHeight),
            selection.right.coerceIn(0, sourceWidth),
            selection.bottom.coerceIn(0, sourceHeight)
        )
        require(clipped.width > 0 && clipped.height > 0) {
            "Select an area inside the captured screen."
        }
        val scale = min(
            requestedScale.coerceAtMost(2.0),
            min(
                MAX_LONG_EDGE.toDouble() / max(clipped.width, clipped.height),
                sqrt(MAX_INPUT_PIXELS.toDouble() / (clipped.width.toLong() * clipped.height))
            )
        )
        val scaledWidth = floor(clipped.width * scale).toInt().coerceAtLeast(1)
        val scaledHeight = floor(clipped.height * scale).toInt().coerceAtLeast(1)
        // Pad unusually narrow selections instead of stretching their glyphs.
        val imageWidth = max(MIN_DETECTOR_EDGE, scaledWidth)
        val imageHeight = max(MIN_DETECTOR_EDGE, scaledHeight)
        return OcrCropPlan(
            clipped, scaledWidth, scaledHeight, imageWidth, imageHeight,
            (imageWidth - scaledWidth) / 2, (imageHeight - scaledHeight) / 2
        )
    }
}

internal object LensOcrText {
    /** No whitespace flattening, case folding, symbol filtering, or text-only deduplication. */
    fun normalize(raw: String): String =
        raw.replace("\r\n", "\n").replace('\r', '\n').trim()

    fun retainLines(lines: List<String>): List<String> =
        lines.map(::normalize).filter { it.isNotEmpty() }
}

internal data class OcrPassQuality(
    val characters: Int,
    val lines: Int,
    val confidence: Float?,
    val medianGlyphHeight: Float?
)

internal object LensOcrRetryPolicy {
    fun needsRetry(quality: OcrPassQuality, contrastRange: Int): Boolean {
        if (contrastRange < 16) return false
        if (quality.characters == 0) return true
        val smallGlyphs = quality.medianGlyphHeight?.let { it > 0f && it < 18f } ?: false
        val weakConfidence = quality.confidence?.let { it < 0.70f } ?: false
        return smallGlyphs || weakConfidence
    }

    /**
     * Prefer the original unless the second pass is materially better. Never concatenate
     * both passes: doing so duplicates text and loses the source-to-box correspondence.
     */
    fun preferRetry(original: OcrPassQuality, retry: OcrPassQuality): Boolean {
        if (original.characters == 0) return retry.characters > 0
        if (retry.characters < original.characters || retry.lines < original.lines || retry.lines == 0) {
            return false
        }
        val originalConfidence = original.confidence
        val retryConfidence = retry.confidence
        if (originalConfidence != null && retryConfidence != null) {
            return retryConfidence >= originalConfidence + 0.04f ||
                (retry.characters > original.characters * 1.15 &&
                    retryConfidence >= originalConfidence)
        }
        return retry.lines >= original.lines &&
            retry.characters > original.characters * 1.20
    }
}
