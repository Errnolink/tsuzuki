package dev.errnolink.tsuzuki.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.robolectric.RuntimeEnvironment
import tachiyomi.domain.track.interactor.GetTracks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RestoreTrackingTest : RestoreFixture() {
    @Test
    fun `a tracker unchanged here takes privacy, title and chapter count from the other device`() = runBlocking {
        val old = BackupTracking(syncId = 2, mediaId = 13, title = "Old", totalChapters = 5)
        val baseline = title.copy(tracking = listOf(old))
        restore(baseline, sync = false)
        dev.errnolink.tsuzuki.sync.SyncedCopies.linksOf(RuntimeEnvironment.getApplication())
            .rememberLinks(listOf(baseline), emptyList(), keep = false)
        val changed = old.copy(private = true, totalChapters = 12, title = "New", trackingUrl = "https://tracker.invalid/13")
        restore(title.copy(version = 8, tracking = listOf(changed)), sync = true)
        val actual = Injekt.get<GetTracks>().await(stored().id).single()
        assertEquals(changed.getTrackImpl().copy(id = actual.id, mangaId = actual.mangaId), actual)
    }

    @Test
    fun `a relink uses only the new work's fields and an omitted service is not a deletion`() = runBlocking {
        val old = BackupTracking(syncId = 2, mediaId = 9, libraryId = 7, title = "Before", lastChapterRead = 40f, score = 9f)
        val other = BackupTracking(syncId = 4, mediaId = 10)
        restore(title.copy(tracking = listOf(old, other)), sync = false)
        val new = BackupTracking(
            syncId = 2, mediaId = 11, libraryId = 3, title = "After", lastChapterRead = 2f, totalChapters = 12,
            status = 3, private = true, startedReadingDate = 123, trackingUrl = "https://tracker.invalid/11",
        )
        restore(title.copy(version = 8, tracking = listOf(new)), sync = true)
        val links = Injekt.get<GetTracks>().await(stored().id)
        assertEquals(10L, links.single { it.trackerId == 4L }.remoteId)
        val actual = links.single { it.trackerId == 2L }
        assertEquals(new.getTrackImpl().copy(id = actual.id, mangaId = actual.mangaId), actual)
        assertEquals(8L, stored().version)
        restore(title.copy(tracking = listOf(old)), sync = true)
        restore(title.copy(tracking = listOf(old)), sync = false)
        assertEquals(actual, Injekt.get<GetTracks>().await(stored().id).single { it.trackerId == 2L })
    }
}
