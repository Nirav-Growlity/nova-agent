package com.nova.agent.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextTest {

    private fun seen(text: String, left: Int, top: Int, right: Int, bottom: Int, block: Int) = SeenText(text, Bounds(left, top, right, bottom), block)

    private val screen = listOf(
        seen("Amul Taaza 500 ml", 40, 400, 400, 440, 1),
        seen("ADD", 480, 400, 540, 440, 2),
        seen("Total \u20b9499", 40, 1900, 260, 1940, 3),
        seen("Place order", 600, 1890, 820, 1930, 4),
        seen("in 9 minutes", 600, 1940, 780, 1970, 4),
    )

    @Test fun `the button under the point, and what is level with it`() {
        val words = PointWords.around(510, 420, screen)
        assertEquals(listOf("ADD"), words.at)
        assertEquals(listOf("Amul Taaza 500 ml"), words.row)
        assertTrue("Place order" in words.elsewhere)
    }

    @Test fun `a tap on a button's padding still finds its words, all lines of it`() {
        assertEquals(listOf("Place order", "in 9 minutes"), PointWords.around(700, 1850, screen).at)
    }

    @Test fun `a tap at the far end of a wide button has its words in the row`() {
        val words = PointWords.around(1040, 1910, screen)
        assertTrue(words.at.isEmpty())
        assertTrue("Place order" in words.row)
    }

    @Test fun `only what is drawn on a control counts as its own`() {
        assertEquals(listOf("Place order", "in 9 minutes"), PointWords.within(Bounds(560, 1860, 1040, 2000), screen).at)
        assertTrue(PointWords.within(Bounds(420, 390, 470, 450), screen).at.isEmpty())
        assertEquals(
            "a button of its own inside the card isn't the card's", listOf("Amul Taaza 500 ml"),
            PointWords.within(Bounds(0, 300, 600, 500), screen, other = listOf(Bounds(460, 390, 560, 450))).at,
        )
    }

    @Test fun `an empty spot leaves everything elsewhere`() {
        val words = PointWords.around(500, 1200, screen)
        assertTrue(words.at.isEmpty() && words.row.isEmpty())
        assertEquals(5, words.elsewhere.size)
    }
}
