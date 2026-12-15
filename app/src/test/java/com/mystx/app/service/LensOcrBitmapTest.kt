package com.mystx.app.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LensOcrBitmapTest {
    @Test
    fun fullFrameCropOwnsItsPixelsAndCannotRecycleTheScreenshot() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.WHITE)
        val crop = prepareOcrCrop(source, Rect(0, 0, 64, 64))
        assertNotSame(source, crop.bitmap)
        crop.bitmap.recycle()
        assertFalse(source.isRecycled)
        assertEquals(Color.WHITE, source.getPixel(0, 0))
        source.recycle()
    }

    @Test
    fun aNewCropDoesNotIncludePixelsOutsideTheSelection() {
        val source = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        for (y in 25 until 75) for (x in 25 until 75) source.setPixel(x, y, Color.WHITE)
        source.setPixel(50, 50, Color.BLUE)
        val crop = prepareOcrCrop(source, Rect(25, 25, 75, 75))
        assertEquals(50, crop.bitmap.width)
        assertEquals(50, crop.bitmap.height)
        assertEquals(Color.WHITE, crop.bitmap.getPixel(0, 0))
        assertEquals(Color.WHITE, crop.bitmap.getPixel(49, 49))
        // A white background fill alone cannot satisfy the crop's actual pixel mapping.
        assertEquals(Color.BLUE, crop.bitmap.getPixel(25, 25))
        crop.bitmap.recycle()
        source.recycle()
    }
}
