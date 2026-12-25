package dev.errnolink.tsuzuki.ui.browse

import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

class BrowseHomeStateTest {

    @Test
    fun `applySelectedSource clears stale shelves and sets loading flags on switch`() {
        val initial = BrowseHomeState(
            selectedSourceId = 1L,
            isLoadingPopular = false,
            isLoadingRecent = false,
            popularManga = persistentListOf(Manga.create().copy(id = 10L)),
            recentManga = persistentListOf(Manga.create().copy(id = 20L)),
            loadError = true,
        )

        val unchanged = applySelectedSource(initial, 1L)
        assertSame(initial, unchanged)

        val switched = applySelectedSource(initial, 2L)
        assertEquals(2L, switched.selectedSourceId)
        assertTrue(switched.isLoadingPopular)
        assertTrue(switched.isLoadingRecent)
        assertTrue(switched.popularManga.isEmpty())
        assertTrue(switched.recentManga.isEmpty())
        assertFalse(switched.loadError)
    }
}
