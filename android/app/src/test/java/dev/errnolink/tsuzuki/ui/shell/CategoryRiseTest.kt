package dev.errnolink.tsuzuki.ui.shell

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CategoryRiseTest {
    private val pitch = 56f

    @Test
    fun `a finger still on the bar picks nothing`() = assertEquals(-1, riseIndex(-1f, pitch, 4, 600f))

    @Test
    fun `each row answers to its own height and the last one to all above it`() {
        assertEquals(listOf(0, 1, 2, 3, 3), listOf(10f, 60f, 130f, 200f, 590f).map { riseIndex(it, pitch, 4, 600f) })
    }

    @Test
    fun `every one of many categories can be reached`() {
        val reached = (0..600).map { riseIndex(it.toFloat(), pitch, 30, 600f) }
        assertEquals((0 until 30).toList(), reached.distinct())
    }

    @Test
    fun `white reads on a white cover down to the foot of the title, and the shade then ends`() {
        val foot = 80f
        val end = 115f
        for (y in 0..80) {
            val grey = 1.0 - coverFadeDim(y.toFloat(), foot, end)
            val luminance = Math.pow((grey + 0.055) / 1.055, 2.4)
            assertTrue(1.05 / (luminance + 0.05) >= 3.0, "at $y")
        }
        assertEquals(0f, coverFadeDim(end, foot, end))
    }
}
