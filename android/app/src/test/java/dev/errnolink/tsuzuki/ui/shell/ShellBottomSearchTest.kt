package dev.errnolink.tsuzuki.ui.shell

import dev.errnolink.tsuzuki.designsystem.SearchCloseAction
import dev.errnolink.tsuzuki.designsystem.searchCloseAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShellBottomSearchTest {

    @Test
    fun `close circle announces clear when query is non-empty and close when empty`() {
        assertEquals(SearchCloseAction.Clear, searchCloseAction(hasText = true))
        assertTrue(searchCloseLabelIsClear(hasQuery = true))

        assertEquals(SearchCloseAction.Close, searchCloseAction(hasText = false))
        assertFalse(searchCloseLabelIsClear(hasQuery = false))
    }
}
