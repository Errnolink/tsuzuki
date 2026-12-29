package eu.kanade.domain.track

import android.content.Context
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import java.io.IOException
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack

/** What finishing a chapter does to the progress on a tracking site that another device also writes to. */
class TrackChapterTest {
    private var local = track(lastRead = 10.0)
    private var site = track(lastRead = 10.0)
    private val sent = mutableListOf<Double>()
    private val saved = mutableListOf<Track>()
    private val delayed = mockk<DelayedTrackingStore>(relaxed = true)
    private var siteDown = false
    private var returned: Track? = null

    private val service = mockk<BaseTracker> {
        every { isLoggedIn } returns true
        every { getRereadingStatus() } returns REREADING
        coEvery { refresh(any()) } answers {
            if (siteDown) throw IOException("down")
            firstArg<DbTrack>().also {
                it.last_chapter_read = site.lastChapterRead
                it.status = site.status
                it.score = site.score
            }
        }
        coEvery { update(any(), true) } answers {
            val sentTrack = firstArg<DbTrack>().also { sent += it.last_chapter_read }
            returned?.toDbTrack() ?: sentTrack
        }
    }

    private fun finish(chapter: Double) = runTest {
        TrackChapter(
            getTracks = mockk<GetTracks> { coEvery { await(1) } returns listOf(local) },
            trackerManager = mockk<TrackerManager> { every { get(TRACKER) } returns service },
            insertTrack = mockk<InsertTrack> { coEvery { await(any()) } answers { saved += firstArg<Track>() } },
            delayedTrackingStore = delayed,
        ).await(mockk<Context>(), 1, chapter)
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    @Test
    fun `progress on the site never goes down`() {
        site = track(lastRead = 50.0, score = 8.0)
        finish(11.0)

        assertEquals(emptyList<Double>(), sent)
        // What the site knows is saved here, so the next chapter needs no look at the site
        assertEquals(listOf(50.0 to 8.0), saved.map { it.lastChapterRead to it.score })
        verify { delayed.remove(local.id) }
    }

    @Test
    fun `a site that is behind gets the chapter`() {
        site = track(lastRead = 9.0)
        finish(11.0)
        assertEquals(listOf(11.0), sent)
        assertEquals(listOf(11.0), saved.map { it.lastChapterRead })
    }

    @Test
    fun `a site returning a new completed entry supplies status and dates immediately`() {
        val completed = track(lastRead = 100.0, status = 2).copy(startDate = 234, finishDate = 456)
        returned = completed
        finish(100.0)
        assertEquals(listOf(completed), saved)
    }

    @Test
    fun `a self hosted tracker returns a search entry without local IDs after accepting the chapter`() {
        mockkObject(DelayedTrackingUpdateJob.Companion)
        every { DelayedTrackingUpdateJob.setupTask(any()) } just runs
        local = local.copy(remoteUrl = "https://books.invalid/api/v1/series/3")
        coEvery { service.update(any(), true) } answers {
            val upload = firstArg<DbTrack>()
            sent += upload.last_chapter_read
            eu.kanade.tachiyomi.data.track.model.TrackSearch.create(TRACKER).apply {
                title = upload.title
                tracking_url = upload.tracking_url
                last_chapter_read = upload.last_chapter_read
                total_chapters = 100
                status = 2
            }
        }

        finish(100.0)

        assertEquals(listOf(100.0), sent)
        val recorded = saved.single()
        assertEquals(local.id, recorded.id)
        assertEquals(local.mangaId, recorded.mangaId)
        assertEquals(local.remoteId, recorded.remoteId)
        assertEquals(local.libraryId, recorded.libraryId)
        assertEquals(100.0, recorded.lastChapterRead)
        assertEquals(2L, recorded.status)
        verify { delayed.remove(local.id) }
        verify(exactly = 0) { delayed.add(any(), any()) }
    }

    @Test
    fun `reading again works as before`() {
        local = track(lastRead = 2.0, status = REREADING)
        site = track(lastRead = 50.0, status = REREADING)
        finish(3.0)
        assertEquals(listOf(3.0), sent)
        assertEquals(listOf(3.0), saved.map { it.lastChapterRead })
    }

    @Test
    fun `a chapter finished without a connection is kept for later`() {
        mockkObject(DelayedTrackingUpdateJob.Companion)
        every { DelayedTrackingUpdateJob.setupTask(any()) } just runs
        siteDown = true
        finish(11.0)
        assertEquals(emptyList<Double>(), sent)
        assertEquals(emptyList<Track>(), saved)
        verify { delayed.add(local.id, 11.0) }
    }

    private fun track(lastRead: Double, status: Long = READING, score: Double = 0.0) = Track(
        id = 7, mangaId = 1, trackerId = TRACKER, remoteId = 3, libraryId = 4, title = "Title", lastChapterRead = lastRead,
        totalChapters = 100, status = status, score = score, remoteUrl = "", startDate = 0, finishDate = 0, private = false,
    )

    private companion object {
        const val TRACKER = 2L
        const val READING = 1L
        const val REREADING = 6L
    }
}
