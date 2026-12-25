package dev.errnolink.tsuzuki.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CategoryTitleStateTest {
    @Test
    fun `a tap opens the names from the current one onwards and round`() {
        val state = CategoryTitleState()
        state.toggle(page = 2, count = 5)
        assertTrue(state.open)
        assertEquals(listOf(2, 3, 4, 0, 1), state.order)
        state.toggle(page = 2, count = 5)
        assertFalse(state.open)
    }

    @Test
    fun `a picked name shows before its covers arrive`() {
        val state = CategoryTitleState()
        state.toggle(page = 0, count = 3)
        state.pick(2)
        assertFalse(state.open)
        assertEquals(2, state.shown(page = 0))
        assertEquals(2, state.shown(page = 1))
        state.arrived(2)
        assertEquals(1, state.shown(page = 1), "from here the covers decide again")
    }

    @Test
    fun `a second pick is not undone when the first one gives up`() {
        val state = CategoryTitleState()
        state.pick(1)
        state.pick(2)
        state.arrived(1)
        assertEquals(2, state.shown(page = 0))
    }

    @Test
    fun `back closes the names once and changes nothing else`() {
        val state = CategoryTitleState()
        state.toggle(page = 1, count = 3)
        assertTrue(state.close())
        assertFalse(state.open)
        assertEquals(1, state.shown(page = 1))
        assertFalse(state.close(), "a second back belongs to the page")
    }

    @Test
    fun `one category or none has nothing to open`() {
        val state = CategoryTitleState()
        state.toggle(page = 0, count = 1)
        assertFalse(state.open)
        state.toggle(page = 0, count = 0)
        assertFalse(state.open)
    }
}
