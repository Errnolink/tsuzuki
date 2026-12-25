package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JoinedActionsTest {
    private fun widths(width: Int, words: Int, count: Int = 4) = joinedWidths(width, cut = 3, words = words, action = 56, count = count, beside = 3)

    @Test
    fun `the set fills its line exactly and nothing in it is cut`() {
        for (width in 288..428) for (words in 80..320 step 7) for (count in 1..5) {
            val w = widths(width, words, count)
            assertEquals(width, w.open + w.whole * (3 + 56), "$width dp, $words, $count actions: $w")
            if (w.whole > 2) assertTrue(w.open >= words, "$w")
            assertTrue(w.whole <= 3, "$w")
        }
    }

    @Test
    fun `folded, every action has at least the size of a finger`() {
        for (width in 328..428) for (count in 4..5) assertTrue(widths(width, 200, count).foldedAction >= 48, "$width dp, $count")
    }

    @Test
    fun `long words leave two actions, short ones three`() {
        assertEquals(2, widths(380, words = 900).whole)
        assertEquals(3, widths(380, words = 190).whole)
        assertEquals(1, widths(380, words = 190, count = 1).whole)
    }

    @Test
    fun `a drag settles where it was going`() {
        assertTrue(settledFold(0.1f, velocity = 3f))
        assertFalse(settledFold(0.9f, velocity = -3f))
        assertTrue(settledFold(0.6f, velocity = 0f))
        assertFalse(settledFold(0.4f, velocity = 0f))
    }

    @Test
    fun `the words are gone before the button is a circle`() {
        assertEquals(1f, foldedWordsAlpha(0f))
        assertEquals(0f, foldedWordsAlpha(0.5f))
    }

    @Test
    fun `a screen reader hears both lines as one name`() {
        assertEquals("Continue, Chapter 98, page 10", JoinedWords("Continue", "Chapter 98, page 10").spoken)
        assertEquals("Start reading", JoinedWords("Start reading").spoken)
    }
}
