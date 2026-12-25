package dev.errnolink.tsuzuki.data

import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.domain.manga.interactor.UpdateManga
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.time.ZonedDateTime

class SmartUpdateDatesTest {
    private val last = ZonedDateTime.parse("2026-01-01T15:00:00Z")
    private val now = last.plusDays(17)
    private fun ZonedDateTime.millis() = toInstant().toEpochMilli()

    private val switch = InMemoryPreference("switch", false, false)
    private val used = InMemoryPreference("dates", false, false)
    private val preferences = mockk<TsuzukiPreferences> {
        every { smartUpdate() } returns switch
        every { smartDates() } returns used
    }
    private val ordinary = last.plusDays(21).toLocalDate().atStartOfDay(last.zone).millis()
    private var library = listOf(
        Manga.create().copy(id = 1, fetchInterval = 7, nextUpdate = ordinary, lastUpdate = last.millis()),
        Manga.create().copy(id = 2, fetchInterval = 0, nextUpdate = 0, lastUpdate = last.millis()),
        Manga.create().copy(id = 3, fetchInterval = -9, nextUpdate = ordinary, lastUpdate = last.millis()),
    )
    private val writes = mutableListOf<MangaUpdate>()
    private var stored = true

    private val dates = SmartUpdateDates(
        preferences,
        mockk<GetFavorites> { coEvery { await() } answers { library } },
        FetchInterval(
            mockk<GetChaptersByMangaId> {
                coEvery { await(any(), any()) } returns (0L..7L).map {
                    val at = last.minusWeeks(it).millis()
                    Chapter.create().copy(chapterNumber = 8.0 - it, dateUpload = at, dateFetch = at)
                }
            },
        ) { preferences.smartUpdate().get() },
        mockk<UpdateManga> {
            coEvery { awaitAll(any()) } answers {
                val updates = firstArg<List<MangaUpdate>>()
                if (stored) {
                    writes += updates
                    library = library.map { manga ->
                        updates.firstOrNull { it.id == manga.id }
                            ?.let { manga.copy(nextUpdate = it.nextUpdate!!, fetchInterval = it.fetchInterval!!) } ?: manga
                    }
                }
                stored
            }
        },
    )

    @Test
    fun `a reader who never turned smart updates on gets no writes`() = runTest {
        dates.refresh(now)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `turning the switch on and off again brings the ordinary dates back`() = runTest {
        val before = library
        switch.set(true)
        dates.refresh(now)
        assertEquals(last.plusDays(7).millis(), library[0].nextUpdate)
        // Never worked out, and the reader's own interval: both stay.
        assertEquals(before.drop(1), library.drop(1))
        dates.refresh(now)
        assertEquals(1, writes.size)

        switch.set(false)
        assertFalse(dates.areCurrent())
        dates.refresh(now)
        assertEquals(before, library)
    }

    @Test
    fun `dates that could not be stored are tried again`() = runTest {
        switch.set(true)
        stored = false
        dates.refresh(now)
        assertFalse(dates.areCurrent())
        stored = true
        dates.refresh(now)
        assertTrue(dates.areCurrent())
    }
}
