package com.mystx.app.service

import org.junit.Assert.*
import org.junit.Test

class LensOcrGeometryTest {
    @Test
    fun clipsSelectionWithoutInventingAnOffscreenCrop() {
        val plan = LensOcrGeometry.plan(200, 100, OcrBounds(-20, -10, 80, 70))
        assertEquals(OcrBounds(0, 0, 80, 70), plan.source)
        assertEquals(
            plan.source,
            plan.toSource(OcrBounds(0, 0, plan.imageWidth, plan.imageHeight))
        )
        assertThrows(IllegalArgumentException::class.java) {
            LensOcrGeometry.plan(200, 100, OcrBounds(201, 0, 220, 50))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LensOcrGeometry.plan(200, 100, OcrBounds(Int.MAX_VALUE, 0, Int.MIN_VALUE, 50))
        }
    }

    @Test
    fun boundsBothLongEdgeAndPixelAreaForLargeScreens() {
        val plan = LensOcrGeometry.plan(4000, 3000, OcrBounds(0, 0, 4000, 3000))
        assertEquals(2000, plan.scaledWidth)
        assertEquals(1500, plan.scaledHeight)
        assertTrue(plan.imageWidth <= LensOcrGeometry.MAX_LONG_EDGE)
        assertTrue(plan.imageHeight <= LensOcrGeometry.MAX_LONG_EDGE)
        assertTrue(plan.imageWidth.toLong() * plan.imageHeight <= LensOcrGeometry.MAX_INPUT_PIXELS)
    }

    @Test
    fun mapsRoundedResizeDimensionsIndependentlyOnEachAxis() {
        val plan = LensOcrGeometry.plan(3300, 1400, OcrBounds(100, 150, 3100, 1150))
        assertEquals(2200, plan.scaledWidth)
        assertEquals(733, plan.scaledHeight)
        assertNotEquals(plan.scaleX, plan.scaleY, 0.000001)
        assertEquals(
            OcrBounds(100, 150, 3100, 1150),
            plan.toSource(OcrBounds(0, 0, 2200, 733))
        )
        // A shared inverse scale would return bottom=900 here, one pixel above the true box.
        assertEquals(
            OcrBounds(1600, 649, 2350, 901),
            plan.toSource(OcrBounds(1100, 366, 1650, 550))
        )
    }

    @Test
    fun padsNarrowSelectionsWithoutDistortingOrLeakingThePaddingIntoCoordinates() {
        val plan = LensOcrGeometry.plan(100, 1000, OcrBounds(40, 0, 43, 1000))
        assertEquals(3, plan.scaledWidth)
        assertEquals(32, plan.imageWidth)
        assertEquals(1.0, plan.scaleX, 0.0)
        assertNull(plan.toSource(OcrBounds(0, 0, 10, 30)))
        assertEquals(
            OcrBounds(40, 0, 43, 1000),
            plan.toSource(OcrBounds(plan.offsetX, 0, plan.offsetX + 3, 1000))
        )
    }

    @Test
    fun adaptiveUpscalingStillRespectsTheSameMemoryBudget() {
        val small = LensOcrGeometry.plan(1000, 800, OcrBounds(0, 0, 400, 200), 2.0)
        assertEquals(800, small.scaledWidth)
        assertEquals(400, small.scaledHeight)
        val large = LensOcrGeometry.plan(1800, 1800, OcrBounds(0, 0, 1800, 1800), 2.0)
        assertTrue(large.imageWidth.toLong() * large.imageHeight <= LensOcrGeometry.MAX_INPUT_PIXELS)
    }

    @Test
    fun preservesRepeatedNumbersOperatorsCaseAndParagraphBreaks() {
        assertEquals(
            listOf("1", "1", "+", "−", "×", "÷", "√", "=", "US", "us", "x² + y²\n= 25"),
            LensOcrText.retainLines(
                listOf("1", "1", "+", "−", "×", "÷", "√", "=", "US", "us", " x² + y²\r\n= 25 ", " ")
            )
        )
    }

    @Test
    fun aFlatBlankCaptureDoesNotTriggerAnUnproductiveSecondPass() {
        val none = OcrPassQuality(0, 0, null, null)
        assertFalse(LensOcrRetryPolicy.needsRetry(none, 3))
        assertTrue(LensOcrRetryPolicy.needsRetry(none, 180))
    }

    @Test
    fun secondPassCannotWinByDroppingRecognizedContent() {
        val original = OcrPassQuality(100, 10, 0.60f, 12f)
        val missingLines = OcrPassQuality(70, 6, 0.98f, 24f)
        assertFalse(LensOcrRetryPolicy.preferRetry(original, missingLines))
        assertFalse(LensOcrRetryPolicy.preferRetry(original, OcrPassQuality(100, 1, 0.98f, 24f)))
        assertTrue(LensOcrRetryPolicy.preferRetry(original, OcrPassQuality(112, 10, 0.82f, 24f)))
    }
}
