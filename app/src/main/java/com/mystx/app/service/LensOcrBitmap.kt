package com.mystx.app.service

import androidx.core.graphics.get
import androidx.core.graphics.createBitmap
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.max

internal data class OcrImageStatistics(
    val low: Int,
    val high: Int,
    val minimum: Int,
    val maximum: Int,
    val background: Int
) {
    val contrastRange: Int get() = maximum - minimum
    val darkBackground: Boolean get() = background < 100 && contrastRange >= 24
    val lowContrast: Boolean get() = high - low in 16..95
}

internal data class OcrEnhancement(val invert: Boolean, val low: Int, val high: Int) {
    fun filter(): ColorMatrixColorFilter {
        val gain = (255f / (high - low).coerceAtLeast(32)).coerceIn(1f, 2f)
        val sign = if (invert) -gain else gain
        val offset = if (invert) high * gain else -low * gain
        val r = 0.2126f * sign
        val g = 0.7152f * sign
        val b = 0.0722f * sign
        return ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    r, g, b, 0f, offset,
                    r, g, b, 0f, offset,
                    r, g, b, 0f, offset,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
}

internal data class PreparedOcrCrop(
    val bitmap: Bitmap,
    val plan: OcrCropPlan,
    val statistics: OcrImageStatistics
)

/**
 * Draws directly into a bounded, independently owned bitmap. Bitmap.createBitmap(source,...)
 * can alias an immutable full-frame source, so it must not be used for an owned OCR crop.
 */
internal fun prepareOcrCrop(
    source: Bitmap,
    selection: Rect,
    requestedScale: Double = 1.0,
    enhancement: OcrEnhancement? = null
): PreparedOcrCrop {
    require(!source.isRecycled) { "The captured screen has expired. Capture it again." }
    val plan = LensOcrGeometry.plan(
        source.width, source.height,
        OcrBounds(selection.left, selection.top, selection.right, selection.bottom),
        requestedScale
    )
    val output = createBitmap(plan.imageWidth, plan.imageHeight)
    try {
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = enhancement?.filter()
        }
        canvas.drawBitmap(
            source,
            Rect(plan.source.left, plan.source.top, plan.source.right, plan.source.bottom),
            Rect(
                plan.offsetX, plan.offsetY,
                plan.offsetX + plan.scaledWidth, plan.offsetY + plan.scaledHeight
            ),
            paint
        )
        return PreparedOcrCrop(output, plan, sampleOcrImage(output, plan))
    } catch (error: Throwable) {
        output.recycle()
        throw error
    }
}

private fun sampleOcrImage(bitmap: Bitmap, plan: OcrCropPlan): OcrImageStatistics {
    val histogram = IntArray(256)
    val border = IntArray(256)
    var samples = 0
    var borderSamples = 0
    var minimum = 255
    var maximum = 0
    val stepX = max(1, (plan.scaledWidth + 63) / 64)
    val stepY = max(1, (plan.scaledHeight + 63) / 64)
    val right = plan.offsetX + plan.scaledWidth
    val bottom = plan.offsetY + plan.scaledHeight
    for (y in plan.offsetY until bottom step stepY) {
        for (x in plan.offsetX until right step stepX) {
            val pixel = bitmap[x, y]
            val luma = (54 * Color.red(pixel) + 183 * Color.green(pixel) +
                19 * Color.blue(pixel) + 128) shr 8
            histogram[luma]++
            samples++
            minimum = minOf(minimum, luma)
            maximum = maxOf(maximum, luma)
            if (x < plan.offsetX + stepX || x >= right - stepX ||
                y < plan.offsetY + stepY || y >= bottom - stepY
            ) {
                border[luma]++
                borderSamples++
            }
        }
    }
    fun percentile(values: IntArray, count: Int, fraction: Double): Int {
        val target = (count * fraction).toInt().coerceAtLeast(1)
        var seen = 0
        for (index in values.indices) {
            seen += values[index]
            if (seen >= target) return index
        }
        return 255
    }
    val low = percentile(histogram, samples, 0.02)
    val high = percentile(histogram, samples, 0.98)
    return OcrImageStatistics(
        low = if (high - low >= 16) low else minimum,
        high = if (high - low >= 16) high else maximum,
        minimum = minimum,
        maximum = maximum,
        background = percentile(border, borderSamples, 0.5)
    )
}
