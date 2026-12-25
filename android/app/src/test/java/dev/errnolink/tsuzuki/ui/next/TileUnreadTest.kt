package dev.errnolink.tsuzuki.ui.next

import dev.errnolink.tsuzuki.ui.library.LibraryTileBadges
import dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TileUnreadTest {
    private val both = LibraryTileBadges(unread = true, continueButton = true)

    /** As the library builds it: a hidden unread badge arrives as no count, but the title is still not read. */
    private fun cover(unread: Long, badges: LibraryTileBadges) =
        tileUnread(LibraryTileOverlays(unread = if (badges.unread) unread else 0, read = unread == 0L), badges)

    @Test
    fun `nothing unread leaves the cover whole in both states`() {
        assertNull(cover(0, both))
        assertNull(cover(0, both.copy(separatePlay = true)))
    }

    @Test
    fun `play and the count are one button until they are kept apart`() {
        listOf(1L, 99L, 999L).forEach { unread ->
            assertEquals(TileUnread(unread, play = true, joined = true), cover(unread, both))
            assertEquals(TileUnread(unread, play = true, joined = false), cover(unread, both.copy(separatePlay = true)))
        }
    }

    @Test
    fun `each setting hides its own half`() {
        assertEquals(TileUnread(5, play = false, joined = true), cover(5, both.copy(continueButton = false)))
        assertEquals(TileUnread(null, play = true, joined = true), cover(5, both.copy(unread = false)))
        assertNull(cover(5, both.copy(unread = false, continueButton = false)))
    }

    @Test
    fun `the count is written out up to three digits`() {
        assertEquals(listOf("1", "99", "999", "999+"), listOf(1L, 99L, 999L, 1000L).map(::unreadLabel))
    }
}
