package com.mystx.app.service

import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class LensTextSelectionTest {
    private fun word(text: String, x: Int, y: Int) =
        ScreenTextWord(text, Rect(x, y, x + 20, y + 15))

    @Test fun backwardDragPreservesRepeatedWordsAndWhitespace() {
        val selection = LensTextSelection()
        selection.setBlocks(listOf(
            ScreenTextBlock("one  one +", Rect(0, 0, 90, 15), listOf(
                word("one", 0, 0), word("one", 30, 0), word("+", 60, 0)
            )),
            ScreenTextBlock("next line", Rect(0, 30, 90, 45), listOf(
                word("next", 0, 30), word("line", 30, 30)
            ))
        ))
        selection.begin(3)
        selection.extend(1)
        assertEquals("one +\nnext", selection.selectedText())
        selection.selectAll()
        assertEquals("one  one +\nnext line", selection.selectedText())
    }

    @Test fun incompleteWordGeometryPreservesWholeLine() {
        val selection = LensTextSelection()
        selection.setBlocks(listOf(ScreenTextBlock("x + y", Rect(0, 0, 90, 15),
            listOf(word("x", 0, 0), word("y", 40, 0)))))
        assertEquals(1, selection.units.size)
        selection.begin(0)
        assertEquals("x + y", selection.selectedText())
        selection.clear()
        assertFalse(selection.hasText)
    }

    @Test fun tapFindsWordAndRejectsBlankArea() {
        val selection = LensTextSelection()
        selection.setBlocks(listOf(ScreenTextBlock("a b", Rect(0, 0, 90, 15),
            listOf(word("a", 0, 0), word("b", 40, 0)))))
        assertEquals(1, selection.hit(45f, 5f, 10f))
        assertNull(selection.hit(500f, 500f, 10f))
    }
}
