package dev.errnolink.tsuzuki.ui.details

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The joined row of the title page: how it divides its line, open and folded. Pure. */
class ContinueFoldTest {
    private val cut = 3
    private val touch = 48

    private fun line(width: Int, words: Int, count: Int = 4) = foldWidths(width, cut, words, touch, count)

    @Test
    fun `open, three actions of one width stand beside Continue and the row is full`() {
        for (width in 288..900) {
            val w = line(width, words = 130)!!
            assertEquals(3, w.whole, "$width: $w")
            assertEquals(width, w.open + w.whole * (w.action + cut), "$width: $w")
            assertTrue(w.open >= 130 && w.action >= touch, "$width: $w")
        }
    }

    @Test
    fun `folded, Continue and any number of actions are equally wide and fill the row`() {
        for (width in 288..900) for (count in 1..7) {
            val w = line(width, words = 130, count)!!
            val used = (count + 1) * w.share + count * cut
            assertTrue(used <= width && width - used <= count, "$width, $count: $w")
        }
    }

    @Test
    fun `longer words make the actions narrower, then leave two, then take a line of their own`() {
        assertEquals(63, line(380, words = 150)!!.action)
        assertEquals(FoldWidths(open = 224, action = 49, whole = 3, share = 73), line(380, words = 222))
        assertEquals(2, line(380, words = 260)!!.whole)
        assertNull(line(380, words = 300))
    }

    @Test
    fun `without actions the button takes the whole line`() {
        assertEquals(FoldWidths(open = 380, action = 0, whole = 0, share = 380), line(380, words = 900, count = 0))
    }

    @Test
    fun `a drag settles where it is thrown`() {
        assertTrue(settledFold(fold = 0.2f, velocity = 3f))
        assertFalse(settledFold(fold = 0.9f, velocity = -3f))
        assertTrue(settledFold(fold = 0.8f, velocity = 0f))
        assertFalse(settledFold(fold = 0.3f, velocity = 0f))
    }

    @Test
    fun `the words leave before the button is narrow`() {
        assertEquals(1f, foldedWordsAlpha(0f))
        assertEquals(0.5f, foldedWordsAlpha(0.15f), 0.001f)
        assertEquals(0f, foldedWordsAlpha(0.3f))
        assertEquals(0f, foldedWordsAlpha(1f))
    }
}
