package eu.kanade.tachiyomi.data.library

import dev.errnolink.tsuzuki.data.library.forUpdateGroup
import eu.kanade.tachiyomi.data.track.TrackStatus
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob.Companion.skipReason
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob.Companion.smartTitle
import exh.source.MERGED_SOURCE_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import java.time.ZoneOffset

class LibraryUpdateQueueTest {
    private fun entry(id: Long, source: Long) = LibraryManga(
        manga = Manga.create().copy(id = id, source = source),
        categories = listOf(0L),
        totalChapters = 0,
        readCount = 0,
        bookmarkCount = 0,
        bookmarkReadCount = 0,
        chapterFlags = 0,
        latestUpload = 0,
        chapterFetchedAt = 0,
        lastRead = 0,
    )

    private val extension = 7_123_456_789_123_456_789L
    private val library = listOf(entry(1, extension), entry(2, MERGED_SOURCE_ID), entry(3, 0))

    @Test
    fun `pulling a source group uses its long ID including merged rather than its position`() {
        fun matching(source: Long) = library.forUpdateGroup(LibraryGroup.BY_SOURCE, source.toString()).map { it.id }

        assertEquals(listOf(1L), matching(extension))
        assertEquals(listOf(2L), matching(MERGED_SOURCE_ID))
        assertEquals(listOf(3L), matching(0))
        assertEquals(emptyList<Long>(), matching(1))
    }

    @Test
    fun `a title on two trackers refreshes in either visible group but not in untracked`() {
        val statuses = mapOf(
            1L to setOf(TrackStatus.READING, TrackStatus.PAUSED),
            2L to setOf(TrackStatus.READING),
        )
        fun matching(status: TrackStatus) =
            library.forUpdateGroup(LibraryGroup.BY_TRACK_STATUS, status.int.toString(), statuses).map { it.id }

        assertEquals(listOf(1L, 2L), matching(TrackStatus.READING))
        assertEquals(listOf(1L), matching(TrackStatus.PAUSED))
        assertEquals(listOf(3L), matching(TrackStatus.OTHER))
    }

    private fun inputs(ids: List<Long>?) = LibraryUpdateJob.manualInputs(
        null, LibraryUpdateJob.Target.CHAPTERS, LibraryGroup.BY_DEFAULT, null, ids,
    )

    @Test
    fun `select all beyond the WorkManager Data limit queues every ID exactly once`() {
        val ids = List(3_007) { Long.MAX_VALUE - it }
        val queued = inputs(ids).flatMap { requireNotNull(it.getLongArray("manga_ids")).asList() }
        assertEquals(ids, queued)
    }

    @Test
    fun `only the last batch of a long selection ends the run`() {
        assertEquals(listOf(true), inputs(null).map { it.getBoolean("batch_last", false) })
        assertEquals(listOf(true), inputs(List(1_000) { it.toLong() }).map { it.getBoolean("batch_last", false) })
        assertEquals(listOf(false, false, true), inputs(List(2_501) { it.toLong() }.reversed()).map { it.getBoolean("batch_last", false) })
    }

    @Test
    fun `an empty selection cannot become a global update`() {
        assertEquals(emptyList<Long>(), inputs(emptyList()).single().getLongArray("manga_ids")?.asList())
        assertNull(inputs(null).single().getLongArray("manga_ids"))
    }

    private val outside = setOf(LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD)

    private fun entry(manga: Manga) = entry(1, extension).copy(manga = manga.copy(id = 1, source = extension))

    @Test
    fun `a disabled title is left out only while the release period setting is on`() {
        val disabled = entry(Manga.create().copy(fetchInterval = -FetchInterval.MANUAL_DISABLE))
        assertEquals(MR.strings.skipped_reason_not_in_release_period, disabled.skipReason(outside, null))
        assertNull(disabled.skipReason(emptySet(), null))
        assertNull(disabled.skipReason(emptySet(), 0L))
    }

    @Test
    fun `a predicted date holds the ordinary schedule but not the smart one`() {
        val later = entry(Manga.create().copy(fetchInterval = 7, nextUpdate = 5_000))
        assertEquals(MR.strings.skipped_reason_not_in_release_period, later.skipReason(outside, 4_999))
        assertNull(later.skipReason(outside, 5_000))
        assertNull(later.skipReason(outside, null))
        assertEquals(0L, later.smartTitle(outside).notBefore)
    }

    @Test
    fun `a fixed interval starts with its own day and only under the release period setting`() {
        val day = 86_400_000L
        val fixed = entry(Manga.create().copy(fetchInterval = -3, nextUpdate = 10 * day + 5))
        assertEquals(10 * day, fixed.smartTitle(outside, ZoneOffset.UTC).notBefore)
        assertEquals(0L, fixed.smartTitle(emptySet(), ZoneOffset.UTC).notBefore)
    }
}
