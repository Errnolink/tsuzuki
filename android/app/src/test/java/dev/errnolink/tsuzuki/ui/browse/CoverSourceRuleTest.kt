package dev.errnolink.tsuzuki.ui.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.Source
import tachiyomi.source.local.LocalSource

/** Whose list feeds the covers on top of Browse: his pick while it is there, else the first favourite, else what Browse shows by itself. */
class CoverSourceRuleTest {
    private fun item(id: Long, pinned: Boolean = false) = BrowseSourceItem(Source(id, "en", "Source $id", true, false), pinned)

    /** Two favourites and three others, the local one among them. */
    private val items = listOf(item(1, pinned = true), item(2, pinned = true), item(3), item(LocalSource.ID), item(4))

    @Test
    fun `his pick is the source of the covers, favourite or not, over everything`() {
        assertEquals(4L, coverSourceId(picked = 4, remembered = 3, current = 1, items = items))
        assertEquals(2L, coverSourceId(picked = 2, remembered = null, current = 1, items = items))
        assertEquals(LocalSource.ID, coverSourceId(picked = LocalSource.ID, remembered = 3, current = null, items = items))
    }

    @Test
    fun `without a pick it is the first favourite, over the source opened last and over what was shown`() {
        assertEquals(1L, coverSourceId(picked = null, remembered = 3, current = 3, items = items))
        assertEquals(2L, coverSourceId(picked = null, remembered = 4, current = 4, items = listOf(item(3), item(2, pinned = true), item(4))))
    }

    @Test
    fun `without a favourite it is what Browse shows by itself, what it shows, else the source opened last, else the first`() {
        val free = listOf(item(LocalSource.ID), item(3), item(4))
        assertEquals(4L, coverSourceId(picked = null, remembered = 3, current = 4, items = free))
        assertEquals(3L, coverSourceId(picked = null, remembered = 3, current = null, items = free))
        assertEquals(3L, coverSourceId(picked = null, remembered = null, current = 9, items = free))
        assertEquals(3L, coverSourceId(picked = null, remembered = 9, current = 9, items = free))
    }

    @Test
    fun `a pick that is gone falls back and takes nothing with it`() {
        assertEquals(1L, coverSourceId(picked = 9, remembered = 3, current = 3, items = items))
        assertEquals(3L, coverSourceId(picked = 9, remembered = 3, current = null, items = listOf(item(3), item(4))))
        assertNull(coverSourceId(picked = 9, remembered = 3, current = 3, items = emptyList()))
    }

    @Test
    fun `the local source is the last resort`() {
        val only = listOf(item(LocalSource.ID, pinned = true), item(LocalSource.ID))
        assertEquals(LocalSource.ID, coverSourceId(picked = null, remembered = null, current = null, items = only))
        assertNull(coverSourceId(picked = null, remembered = null, current = null, items = emptyList()))
    }
}
