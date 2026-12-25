package dev.errnolink.tsuzuki.ui.reader.stage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StageScrubRowTest {
    private fun at(away: Float) = scrubRowOffset(away, middle = 120f, neighbour = 80f, gap = 10f)

    @Test
    fun `every gap in the row is the same`() {
        assertEquals(0f, at(0f))
        // Half the wide page, the gap, half a small one.
        assertEquals(60f + 10f + 40f, at(1f))
        assertEquals(at(1f) + 90f, at(2f))
        assertEquals(at(2f) + 90f, at(3f))
    }

    @Test
    fun `both sides mirror each other and the way between two places is even`() {
        assertEquals(-at(2f), at(-2f))
        assertEquals((at(1f) + at(2f)) / 2f, at(1.5f))
    }

    @Test
    fun `the strip preview cuts the same screen the strip will show`() {
        val pages = listOf(1000f, 600f, 2000f)
        fun screen(at: Float, gap: Float = 0f) = stripPieces(at, pages.size, screen = 900f, gap = gap) { pages[it] }

        assertEquals(listOf(StripPiece(0, 0f, 1000f)), screen(0f))
        // A quarter into the first page the second one comes up below it.
        assertEquals(listOf(StripPiece(0, -250f, 1000f), StripPiece(1, 750f, 600f)), screen(0.25f))
        assertEquals(listOf(StripPiece(1, -300f, 600f), StripPiece(2, 300f, 2000f)), screen(1.5f))
        // A gap belongs to the page above it, as it does in the viewer.
        assertEquals(listOf(StripPiece(1, -310f, 600f), StripPiece(2, 310f, 2000f)), screen(1.5f, gap = 20f))
        assertEquals(listOf(StripPiece(2, 0f, 2000f)), screen(2f))
    }

    @Test
    fun `the strip preview moves without steps`() {
        val tops = (0..100).map { stripPieces(it / 100f, 3, 900f, 0f) { 1000f }.first().top }
        tops.zipWithNext { a, b -> assertEquals(if (a == -990f) 990f else -10f, b - a, 0.01f) }
    }
}
