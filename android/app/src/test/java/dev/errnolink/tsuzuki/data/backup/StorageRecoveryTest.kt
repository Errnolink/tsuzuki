package dev.errnolink.tsuzuki.data.backup

import android.net.Uri
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.tachiyomi.data.download.DownloadPendingDeleter
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class StorageRecoveryTest {
    @Test
    fun `a folder missing at first use works when mounted without choosing it again`() {
        val app = RuntimeEnvironment.getApplication()
        val mount = File(app.cacheDir, "removable")
        val prefs = StoragePreferences(mockk { every { path() } returns Uri.fromFile(mount).toString() }, MutableTestPreferenceStore())
        val storage = StorageManager(app, prefs)
        assertNull(storage.getDownloadsDirectory())
        check(mount.mkdir())
        assertNotNull(storage.getDownloadsDirectory())
        assertNotNull(storage.getAutomaticBackupsDirectory())
    }

    @Test
    fun `a deferred delete still points at the attached source after a restart`() {
        val app = RuntimeEnvironment.getApplication()
        val manga = Manga.create().copy(id = 7, source = 1, url = "/book", ogTitle = "Book")
        val chapter = Chapter.create().copy(id = 9, mangaId = 7, originId = 14, name = "First", url = "/1", read = true)
        DownloadPendingDeleter(app, Json).addChapters(listOf(chapter), manga)
        val pending = DownloadPendingDeleter(app, Json).getPendingChapters()
        assertEquals(14L, pending.values.single().single().originId)
        assertEquals(7L, pending.values.single().single().mangaId)
        assertEquals(true, pending.values.single().single().read)
    }
}
