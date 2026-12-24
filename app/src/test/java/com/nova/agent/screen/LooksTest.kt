package com.nova.agent.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LooksTest {
    private val w = 200
    private val h = 400
    private fun page(change: (IntArray) -> Unit = {}) = Looks.of(IntArray(w * h) { 0xFFF0F0F0.toInt() }.also(change), w, h)

    @Test fun `the same page looks the same`() = assertFalse(page().differsFrom(page()))

    @Test fun `a small tick is noticed`() {
        val ticked = page { px -> for (i in 0 until 9) for (d in 0..1) px[(100 + i) * w + 50 + i + d] = 0xFF207020.toInt() }
        assertTrue(page().differsFrom(ticked))
    }

    @Test fun `faint drawing noise is not a change`() {
        val noisy = page { px -> for (i in px.indices step 3) px[i] = 0xFFEEEEEE.toInt() }
        assertFalse(page().differsFrom(noisy))
    }

    @Test fun `another size is another page`() = assertTrue(page().differsFrom(Looks.of(IntArray(100), 10, 10)))

    @Test fun `typed text is compared loosely`() {
        assertFalse(TypedText.differs("9876543210", "98765 43210"))
        assertFalse(TypedText.differs("milk", null))
        assertFalse(TypedText.differs("milk", "Milk "))
        assertTrue(TypedText.differs("milk", ""))
        assertTrue(TypedText.differs("milk", "Search for bread"))
        assertFalse(TypedText.differs("\u0926\u0942\u0927", "\u0926\u0942\u0927"))
    }
}
