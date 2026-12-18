package com.mystx.app.service

import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor

/** Local selection can overlap a node. AI actions must never include a partial node. */
internal fun lensFallbackForAction(
    mode: LensMode,
    crop: Rect,
    blocks: List<ScreenTextBlock>
): List<ScreenTextBlock> = when (mode) {
    LensMode.EXTRACT, LensMode.QR_SCAN -> blocks
    else -> blocks.filter { !it.bounds.isEmpty && crop.contains(it.bounds) }
}

/** Accessibility coordinates are display pixels, whereas the screenshot can be scaled. */
internal fun mapScreenText(
    blocks: List<ScreenTextBlock>,
    displayWidth: Int,
    displayHeight: Int,
    imageWidth: Int,
    imageHeight: Int
): List<ScreenTextBlock> {
    if (displayWidth <= 0 || displayHeight <= 0 || imageWidth <= 0 || imageHeight <= 0) return emptyList()
    val sx = imageWidth.toDouble() / displayWidth
    val sy = imageHeight.toDouble() / displayHeight
    return blocks.mapNotNull { block ->
        val b = block.bounds
        val mapped = Rect(
            floor(b.left * sx).toInt().coerceIn(0, imageWidth),
            floor(b.top * sy).toInt().coerceIn(0, imageHeight),
            ceil(b.right * sx).toInt().coerceIn(0, imageWidth),
            ceil(b.bottom * sy).toInt().coerceIn(0, imageHeight)
        )
        if (mapped.isEmpty) null else ScreenTextBlock(block.text, mapped)
    }
}
