package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverPlacesTest {
    private val density = Density(2f)
    private fun places(width: Int, height: Int, low: Boolean = height < 480, rtl: Boolean = false, left: Float = 0f) =
        density.coverPlaces(width * 2f, height * 2f, Edges(left = left, top = 48f, bottom = 40f), low, rtl)

    @Test
    fun `the cover stands in the upper middle and leaves the covers below in sight`() {
        for ((width, height) in listOf(412 to 892, 360 to 640, 800 to 1280, 1280 to 800, 600 to 960)) {
            val places = places(width, height)
            assertEquals(width.toFloat(), places.slot.center.x, 0.5f)
            assertTrue(places.slot.center.y < height, "$width x $height: ${places.slot}")
            // The name, the buttons and the room around them.
            assertTrue(places.slot.bottom + 2 * (12 + 24 + 12 + 48 + 20) < 2 * height - 80, "$width x $height")
            assertTrue(places.slotAt(1f).height < places.slot.height)
        }
    }

    @Test
    fun `on a low window the words stand beside the cover, on the other side when read from the right`() {
        val left = places(892, 412, left = 72f)
        assertTrue(left.beside)
        assertTrue(left.slot.left > 72f && left.slot.right < left.words.start)
        assertTrue(left.slot.bottom < 412 * 2 - 40 - 100)
        val right = places(892, 412, rtl = true, left = 72f)
        assertTrue(right.slot.left > right.words.endInclusive && right.words.start > 72f)
    }

    @Test
    fun `at rest all buttons have one width`() {
        for (count in 3..5) {
            val edges = segmentEdges(760, 6, List(count) { 1f }, List(count) { 0f }, List(count) { 300 }, 64)
            val widths = edges.zipWithNext { a, b -> b - a - 6 }
            assertTrue(widths.max() - widths.min() <= 1, "$widths")
            assertEquals(766, edges.last())
        }
    }

    @Test
    fun `a held button has room for its name and the others give way evenly`() {
        val edges = segmentEdges(760, 6, List(5) { 1f }, listOf(0f, 1f, 0f, 0f, 0f), List(5) { 300 }, 64)
        val widths = edges.zipWithNext { a, b -> b - a - 6 }
        assertEquals(300, widths[1])
        assertTrue((widths - 300).let { it.max() - it.min() <= 1 && it.min() >= 64 }, "$widths")
        assertEquals(766, edges.last())
        // A long name takes no more than the others can spare.
        val long = segmentEdges(760, 6, List(5) { 1f }, listOf(0f, 1f, 0f, 0f, 0f), List(5) { 2000 }, 64).zipWithNext { a, b -> b - a - 6 }
        assertTrue(long.min() >= 63, "$long")
        // A short one still grows.
        val short = segmentEdges(960, 6, List(3) { 1f }, listOf(1f, 0f, 0f), List(3) { 100 }, 64).zipWithNext { a, b -> b - a - 6 }
        assertTrue(short[0] > short[1] * 1.3f, "$short")
    }

    @Test
    fun `a cover in its slot is whole`() {
        val slot = Rect(10f, 10f, 210f, 310f)
        for (ratio in listOf(0.4f, 0.65f, 0.7f, 4f / 3f)) {
            val at = fitted(slot, ratio)
            assertEquals(ratio, at.width / at.height, 1e-3f)
            assertTrue(at.left >= 9.9f && at.right <= 210.1f && at.top >= 9.9f)
            assertEquals(310f, at.bottom, 1e-2f)
        }
    }
}
