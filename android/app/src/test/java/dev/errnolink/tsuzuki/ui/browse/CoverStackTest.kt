package dev.errnolink.tsuzuki.ui.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverStackTest {
    @Test
    fun `the front cover is whole and nothing lies on it`() =
        assertEquals(StackPlace(right = 0f, scale = 1f, shade = 0f, alpha = 1f), stackPlace(0f))

    @Test
    fun `the next covers look out on the right, each behind the one before`() {
        val places = listOf(0f, 1f, 2f).map(::stackPlace)
        places.zipWithNext { nearer, further ->
            assertTrue(further.right > nearer.right)
            assertTrue(further.scale < nearer.scale)
            assertTrue(further.shade > nearer.shade)
            // Its left edge stays hidden, so no gap opens between two covers.
            assertTrue(1f + further.right - further.scale < 1f + nearer.right)
        }
    }

    @Test
    fun `a swipe takes the front one left with the finger and brings the next one forward`() {
        assertEquals(-0.5f, stackPlace(-0.5f).right)
        assertEquals(1f, stackPlace(-0.5f).scale)
        val coming = listOf(1f, 0.5f, 0f).map(::stackPlace)
        assertTrue(coming.zipWithNext().all { (before, after) -> after.right < before.right && after.scale > before.scale && after.shade < before.shade })
    }
}
