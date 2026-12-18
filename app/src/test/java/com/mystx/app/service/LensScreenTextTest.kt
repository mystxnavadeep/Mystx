package com.mystx.app.service

import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class LensScreenTextTest {
    @Test fun aiFallbackExcludesPartiallySelectedNodesWhileLocalCopyKeepsThem() {
        val crop = Rect(10, 10, 100, 100)
        val inside = ScreenTextBlock("selected", Rect(crop))
        val partial = ScreenTextBlock("outside secret", Rect(9, 15, 80, 60))
        val blocks = listOf(inside, partial)
        for (mode in listOf(LensMode.TRANSLATE, LensMode.REPLY, LensMode.SOLVE, LensMode.SUMMARIZE)) {
            assertEquals(listOf(inside), lensFallbackForAction(mode, crop, blocks))
            assertTrue(lensFallbackForAction(mode, crop, listOf(partial)).isEmpty())
        }
        assertEquals(blocks, lensFallbackForAction(LensMode.EXTRACT, crop, blocks))
    }

    @Test fun remapsVisibleNodeBoundsToScreenshotWithoutDroppingRepeatedText() {
        val result = mapScreenText(listOf(
            ScreenTextBlock("Kk", Rect(10, 20, 50, 40)),
            ScreenTextBlock("Kk", Rect(10, 60, 50, 80)),
            ScreenTextBlock("off screen", Rect(10, 900, 30, 950))
        ), 400, 800, 200, 400)
        assertEquals(listOf("Kk", "Kk"), result.map { it.text })
        assertEquals(Rect(5, 10, 25, 20), result[0].bounds)
        assertEquals(Rect(5, 30, 25, 40), result[1].bounds)
    }
}
