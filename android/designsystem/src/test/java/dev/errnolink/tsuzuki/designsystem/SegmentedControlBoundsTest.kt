package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SegmentedControlBoundsTest {

    @Test
    fun `empty options yields null without throwing`() {
        assertNull(clampSelectedSegmentIndex(0, 0))
        assertNull(clampSelectedSegmentIndex(-1, 0))
    }

    @Test
    fun `out-of-range selectedIndex clamps into available options`() {
        assertEquals(0, clampSelectedSegmentIndex(-2, 3))
        assertEquals(2, clampSelectedSegmentIndex(5, 3))
        assertEquals(0, clampSelectedSegmentIndex(2, 1))
    }

    @Test
    fun `in-range selectedIndex is preserved`() {
        assertEquals(1, clampSelectedSegmentIndex(1, 3))
    }
}
