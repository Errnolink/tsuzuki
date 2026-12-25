package dev.errnolink.tsuzuki.ui.shell

import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.home.ClassicTabs
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ShellNavigationTabsTest {
    @Test
    fun `classic keeps Updates and History out of the bar when both are hidden`() {
        val visible = visibleNavigationTabs(ClassicTabs) { it != UpdatesTab && it != HistoryTab }

        assertEquals(listOf<Tab>(LibraryTab, BrowseTab, MoreTab), visible)
    }

    @Test
    fun `classic keeps the four remaining tabs when one of them is hidden`() {
        val visible = visibleNavigationTabs(ClassicTabs) { it != HistoryTab }

        assertEquals(listOf<Tab>(LibraryTab, UpdatesTab, BrowseTab, MoreTab), visible)
    }
}
