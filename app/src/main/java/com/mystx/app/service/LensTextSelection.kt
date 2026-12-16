package com.mystx.app.service

import android.graphics.Rect
import kotlin.math.max

/** A contiguous reading-order range of OCR words, with exact source whitespace. */
internal class LensTextSelection {
    data class UnitBounds(val lineIndex: Int, val start: Int, val end: Int, val bounds: Rect)

    private var lines: List<ScreenTextBlock> = emptyList()
    var units: List<UnitBounds> = emptyList()
        private set
    private var anchor: Int? = null
    private var endpoint: Int? = null

    val hasText: Boolean get() = units.isNotEmpty()

    fun setBlocks(blocks: List<ScreenTextBlock>) {
        lines = blocks.filter { it.text.isNotBlank() }
        units = lines.flatMapIndexed { lineIndex, line ->
            var offset = 0
            val mapped = ArrayList<UnitBounds>()
            for (word in line.words) {
                if (word.text.isEmpty() || word.bounds.isEmpty) {
                    mapped.clear()
                    break
                }
                val start = line.text.indexOf(word.text, offset)
                if (start < 0 || line.text.substring(offset, start).any { !it.isWhitespace() }) {
                    mapped.clear()
                    break
                }
                val end = start + word.text.length
                mapped.add(UnitBounds(lineIndex, start, end, Rect(word.bounds)))
                offset = end
            }
            // If ML Kit's word spans are incomplete, use the whole line rather than
            // losing punctuation, mathematical operators, or other recognized text.
            if (mapped.isEmpty() || line.text.substring(offset).any { !it.isWhitespace() }) {
                listOf(UnitBounds(lineIndex, 0, line.text.length, Rect(line.bounds)))
            } else mapped
        }
        clearSelection()
    }

    fun clear() {
        lines = emptyList()
        units = emptyList()
        clearSelection()
    }

    fun clearSelection() {
        anchor = null
        endpoint = null
    }

    fun begin(index: Int) {
        if (index !in units.indices) return
        anchor = index
        endpoint = index
    }

    fun extend(index: Int) {
        if (anchor != null && index in units.indices) endpoint = index
    }

    fun selectAll() {
        if (units.isNotEmpty()) {
            anchor = 0
            endpoint = units.lastIndex
        }
    }

    private fun range(): IntRange? {
        val first = anchor ?: return null
        val last = endpoint ?: return null
        return minOf(first, last)..maxOf(first, last)
    }

    fun isSelected(index: Int): Boolean = range()?.contains(index) == true

    fun hit(x: Float, y: Float, maxDistance: Float): Int? {
        units.indexOfFirst { x >= it.bounds.left && x < it.bounds.right &&
            y >= it.bounds.top && y < it.bounds.bottom }.takeIf { it >= 0 }?.let { return it }
        var best = maxDistance * maxDistance
        var nearest: Int? = null
        units.forEachIndexed { index, unit ->
            val b = unit.bounds
            val dx = max(0f, max(b.left - x, x - b.right))
            val dy = max(0f, max(b.top - y, y - b.bottom))
            val distance = dx * dx + dy * dy
            if (distance < best) {
                best = distance
                nearest = index
            }
        }
        return nearest
    }

    fun selectedText(): String {
        val range = range() ?: return ""
        return units.slice(range).groupBy { it.lineIndex }.entries.joinToString("\n") { (index, group) ->
            lines[index].text.substring(group.first().start, group.last().end)
        }
    }
}
