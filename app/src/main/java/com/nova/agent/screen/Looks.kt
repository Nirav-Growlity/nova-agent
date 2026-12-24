package com.nova.agent.screen

import kotlin.math.abs

/**
 * What a picture looks like in small grey squares, to tell whether an action changed anything.
 * A square is about the size of a tick or a heart, so a small icon switching still shows.
 */
class Looks private constructor(private val cells: IntArray, private val columns: Int) {

    fun differsFrom(other: Looks): Boolean =
        columns != other.columns || cells.size != other.cells.size || cells.indices.any { abs(cells[it] - other.cells[it]) > NOTICEABLE }

    companion object {
        private const val CELL = 10
        /** Out of 255: more than the noise of drawing the same thing again. */
        private const val NOTICEABLE = 6

        /** [pixels] as Bitmap.getPixels gives them. */
        fun of(pixels: IntArray, width: Int, height: Int): Looks {
            val columns = (width + CELL - 1) / CELL
            val rows = (height + CELL - 1) / CELL
            val sum = IntArray(columns * rows)
            val count = IntArray(columns * rows)
            for (y in 0 until height) for (x in 0 until width) {
                val p = pixels[y * width + x]
                val cell = y / CELL * columns + x / CELL
                sum[cell] += ((p shr 16 and 0xFF) * 3 + (p shr 8 and 0xFF) * 6 + (p and 0xFF)) / 10
                count[cell]++
            }
            return Looks(IntArray(sum.size) { sum[it] / count[it] }, columns)
        }
    }
}

/** Whether a box holds what was typed. */
object TypedText {
    /**
     * True only when [found] is clearly something else. Boxes may add spaces or dashes (phone
     * numbers), and some don't tell their text at all: those count as typed.
     */
    fun differs(typed: String, found: String?): Boolean {
        if (found == null) return false
        val want = letters(typed)
        return want.isNotEmpty() && !letters(found).contains(want)
    }

    private fun letters(text: String) = text.lowercase().filter { it.isLetterOrDigit() }
}
