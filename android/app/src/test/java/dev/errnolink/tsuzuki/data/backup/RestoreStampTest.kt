package dev.errnolink.tsuzuki.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.domain.track.interactor.SyncChapterProgressWithTrack
import eu.kanade.tachiyomi.data.track.Tracker
import io.mockk.every
import io.mockk.mockk
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
abstract class RestoreFixture {
    protected val title = BackupManga(source = 555, url = "/title/7", title = "Title", version = 7, lastModifiedAt = 200)

    protected suspend fun restore(record: BackupManga, sync: Boolean) {
        val errors = BackupRestorer(RuntimeEnvironment.getApplication(), notifier = null, isSync = sync).restore(
            Backup(backupManga = listOf(record), backupCategories = listOf(BackupCategory(name = "Books", order = 2))),
            RestoreOptions(appSettings = false, sourceSettings = false, extensionStores = false, savedSearchesFeeds = false),
        )
        assertEquals(emptyList<Any>(), errors)
    }

    protected suspend fun stored() = Injekt.get<GetMangaByUrlAndSourceId>().await(title.url, title.source)!!
}

class RestoreStampTest : RestoreFixture() {

    @Test
    fun `a synced title enters with its own stamp despite its shelf and tracker`() = runBlocking {
        val incoming = title.copy(categories = listOf(2), tracking = listOf(BackupTracking(syncId = 1, mediaId = 29)))
        restore(incoming, sync = true)
        assertEquals(7L, stored().version)
        assertEquals(29L, Injekt.get<GetTracks>().await(stored().id).single().remoteId)
        restore(incoming, sync = true)
        assertEquals(7L, stored().version)
    }

    @Test
    fun `adopting the remote read chapters does not promote the local title over a newer copy`() = runBlocking {
        val row = BackupTracking(syncId = 2, mediaId = 13, title = "Book", lastChapterRead = 1f)
        val chapter = BackupChapter(url = "/chapter/1", name = "One", chapterNumber = 1f)
        restore(title.copy(tracking = listOf(row), chapters = listOf(chapter)), sync = false)
        val initial = stored()
        val tracker = mockk<Tracker> { every { hasNotStartedReading(any()) } returns false }
        Injekt.get<SyncChapterProgressWithTrack>().sync(initial.id, row.getTrackImpl().copy(mangaId = initial.id), tracker)
        assertEquals(true, Injekt.get<GetChaptersByMangaId>().await(initial.id).single().read)
        assertEquals(initial.version, stored().version)
        assertEquals(initial.lastModifiedAt, stored().lastModifiedAt)
    }
}
