package com.mystx.app.service

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MystxLensOcrEngineTest {
    @Test fun preservesResolutionAndUpscalesSmallSelections() {
        assertEquals(1080 to 2100, MystxLensOcrEngine.scaledSize(1080, 2100))
        assertEquals(800 to 400, MystxLensOcrEngine.scaledSize(400, 200))
        assertEquals(1100 to 2200, MystxLensOcrEngine.scaledSize(1500, 3000))
    }
    @Test fun remapsAxesAndClipsToSelection() {
        val crop = Rect(100, 200, 300, 500)
        assertEquals(Rect(100, 200, 300, 500),
            MystxLensOcrEngine.mapBounds(Rect(-1, -1, 401, 401), crop, .5f, .75f))
        assertEquals(Rect(105, 215, 110, 230),
            MystxLensOcrEngine.mapBounds(Rect(10, 20, 20, 40), crop, .5f, .75f))
        assertNull(MystxLensOcrEngine.mapBounds(Rect(500, 500, 600, 600), crop, .5f, .75f))
    }
    @Test fun retainsLineBreaksAndMathSymbols() {
        assertEquals("x = 2\n+\n3", MystxLensOcrEngine.cleanText("  x = 2  \n+\n3  "))
    }
}
