package dev.errnolink.tsuzuki.data.backup

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RestoreReplayTest : RestoreFixture() {
    @Test
    fun `restoring a further page is a local edit that survives the old PC reply and a second import`() = runBlocking {
        val pc = BackupChapter(url = "/c", name = "One", version = 8, lastPageRead = 3)
        val file = pc.copy(version = 1, lastPageRead = 21, bookmark = true)
        val prefs = Injekt.get<SyncPreferences>()
        restore(title.copy(chapters = listOf(pc)), sync = true)
        prefs.fullSyncRequested().set(false)
        repeat(2) { restore(title.copy(chapters = listOf(file)), sync = false) }
        restore(title.copy(chapters = listOf(pc)), sync = true)
        val chapter = Injekt.get<GetChaptersByMangaId>().await(stored().id).single()
        assertEquals(21L, chapter.lastPageRead)
        assertEquals(true, chapter.bookmark)
        assertEquals(9L, chapter.version)
        assertEquals(true, prefs.fullSyncRequested().get())
    }

    @Test
    fun `a second file with an older equal-version stamp cannot undo the first file's edits`() = runBlocking {
        restore(title.copy(notes = "mine", customTitle = "My copy", viewer_flags = 5), sync = false)
        restore(title.copy(lastModifiedAt = 100, notes = "old", customTitle = "Old copy", viewer_flags = 1, categories = listOf(2)), sync = false)
        val manga = stored()
        assertEquals("mine", manga.notes)
        assertEquals(5L, manga.viewerFlags)
        assertEquals("My copy", Injekt.get<GetCustomMangaInfo>().get(manga.id)?.title)
        assertEquals(200L, manga.lastModifiedAt)
        assertEquals(emptyList<String>(), Injekt.get<tachiyomi.domain.category.interactor.GetCategories>().await(manga.id).map { it.name })
    }
}
