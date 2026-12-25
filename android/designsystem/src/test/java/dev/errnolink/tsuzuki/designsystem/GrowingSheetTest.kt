package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GrowingSheetTest {
    private fun release(at: Float, velocity: Float = 0f, growable: Boolean = true) = growingRelease(at, velocity, fast = 2f, growable)

    @Test
    fun `a slow finger leaves the card at the nearest place`() {
        assertEquals(SheetCard, release(0.2f))
        assertEquals(SheetPage, release(0.6f))
        assertEquals(SheetCard, release(-0.2f))
        assertEquals(SheetGone, release(-0.6f))
    }

    @Test
    fun `a throw goes one place on and never past the card`() {
        assertEquals(SheetPage, release(0.05f, 5f))
        assertEquals(SheetGone, release(-0.05f, -5f))
        assertEquals(SheetCard, release(0.8f, -5f))
        assertEquals(SheetCard, release(-0.8f, 5f))
    }

    @Test
    fun `without a page the card only closes`() {
        assertEquals(SheetCard, release(0.05f, 5f, growable = false))
        assertEquals(SheetCard, release(0.9f, growable = false))
        assertEquals(SheetGone, release(-0.6f, growable = false))
    }
}
