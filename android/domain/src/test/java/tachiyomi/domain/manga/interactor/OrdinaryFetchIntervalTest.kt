package tachiyomi.domain.manga.interactor

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.time.ZonedDateTime

/** The ordinary schedule, smart updates off, "Predict next release time" on as it is by default. */
class OrdinaryFetchIntervalTest {
    private val lastRelease = ZonedDateTime.parse("2026-01-01T15:00:00Z")

    private class Seen(val checks: Int, val rewrites: Int)

    /** One library update a day at 20:00 for [days] days after the last release. Nothing new appears. */
    private suspend fun daily(chapterCount: Int, days: IntRange): Seen {
        val chapters = (0 until chapterCount).map {
            val at = lastRelease.minusWeeks(it.toLong()).toInstant().toEpochMilli()
            Chapter.create().copy(id = it + 1L, url = "/$it", dateUpload = at, dateFetch = at)
        }
        val get = mockk<GetChaptersByMangaId> { coEvery { await(any(), any()) } returns chapters }
        val interval = FetchInterval(get)
        var manga = Manga.create().copy(
            id = 1,
            lastUpdate = lastRelease.toInstant().toEpochMilli(),
            ogStatus = 1,
        )
        var checks = 0
        var rewrites = 0
        for (day in 0..days.last) {
            val now = lastRelease.plusDays(day.toLong()).withHour(20)
            val window = interval.getWindow(now)
            // LibraryUpdateJob: a title past the window is skipped
            if (manga.nextUpdate > window.second) continue
            if (day in days) checks++
            // SyncChaptersWithSource, nothing new
            if (manga.fetchInterval == 0 || manga.nextUpdate < window.first) {
                if (day in days) rewrites++
                val update = interval.toMangaUpdate(manga, now, window)
                manga = manga.copy(nextUpdate = update.nextUpdate!!, fetchInterval = update.fetchInterval!!)
            }
        }
        return Seen(checks, rewrites)
    }

    @Test
    fun `a weekly title on a break is not asked for every day`() = runTest {
        val seen = daily(chapterCount = 8, days = 14..103)
        assertTrue(seen.checks < 45, "${seen.checks} checks in 90 days")
    }

    @Test
    fun `a new title with two chapters is not asked for every day`() = runTest {
        val seen = daily(chapterCount = 2, days = 14..103)
        assertTrue(seen.checks < 45, "${seen.checks} checks in 90 days")
    }

    @Test
    fun `a check that finds nothing does not write the title again every time`() = runTest {
        val seen = daily(chapterCount = 8, days = 14..103)
        assertTrue(seen.rewrites < 45, "${seen.rewrites} writes in 90 days, ${seen.checks} checks")
    }
}
