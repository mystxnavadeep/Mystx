package com.mystx.app.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensDeviceTest {
    @Test
    fun bundledRecognizerReadsOnlyTheSelectedRegion() {
        val image = Bitmap.createBitmap(900, 500, Bitmap.Config.ARGB_8888)
        try {
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 76f
            }
            Canvas(image).apply {
                drawColor(Color.WHITE)
                drawText("PRIVATE 7924", 80f, 110f, ink)
                drawText("HELLO WORLD", 80f, 370f, ink)
            }
            val crop = Rect(40, 235, 860, 465)
            val blocks = runBlocking {
                withTimeout(60_000) {
                    MystxLensOcrEngine.recognizeTextInCrop(image, crop)
                }
            }
            val result = blocks.joinToString(" ") { it.text }.uppercase()
            assertTrue(result, "HELLO" in result && "WORLD" in result)
            assertFalse(result, "PRIVATE" in result || "7924" in result)
            assertTrue(blocks.all { crop.contains(it.bounds) })
            assertFalse(image.isRecycled)
        } finally {
            MystxLensOcrEngine.releaseResources()
            image.recycle()
        }
    }
}
