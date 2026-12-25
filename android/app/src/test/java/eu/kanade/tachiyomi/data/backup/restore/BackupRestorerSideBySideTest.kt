package eu.kanade.tachiyomi.data.backup.restore

import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** The parts of a backup are restored at the same time, on several threads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BackupRestorerSideBySideTest {
    private val stores = mockk<ExtensionStoreRestorer>()
    private val titles = mockk<MangaRestorer> { coEvery { sortByNew(any()) } answers { firstArg() } }
    private val options = RestoreOptions(
        libraryEntries = true, categories = false, appSettings = false, extensionStores = true, sourceSettings = false, savedSearchesFeeds = false,
    )

    private fun restorer() = BackupRestorer(
        context = RuntimeEnvironment.getApplication(), notifier = null, isSync = false,
        extensionStoreRestorer = stores, mangaRestorer = titles,
    )

    private fun BackupRestorer.field(name: String) = BackupRestorer::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)!!

    private fun store(name: String) = mockk<BackupExtensionStore>(relaxed = true).also { every { it.name } returns name }

    @Test
    fun `no error line and no step is lost when two parts report at the same time`() {
        coEvery { stores.invoke(any()) } throws IllegalStateException("broken store")
        coEvery { titles.restore(any(), any()) } throws IllegalStateException("broken title")
        val store = store("Store")
        val title = BackupManga(source = 1, url = "/a", title = "A")
        repeat(5) {
            val restorer = restorer()
            val backup = Backup(backupManga = List(EACH) { title }, backupExtensionStores = List(EACH) { store })
            val errors = runBlocking(Dispatchers.Default) { restorer.restore(backup, options) }
            assertEquals(2 * EACH, errors.size)
            assertEquals("${2 * EACH}", restorer.field("restoreProgress").toString())
        }
    }

    @Test
    fun `stopping a restore is no error of the store it was at`() {
        val reached = CompletableDeferred<Unit>()
        coEvery { stores.invoke(any()) } coAnswers { reached.complete(Unit); awaitCancellation() }
        val restorer = restorer()
        runBlocking(Dispatchers.Default) {
            val running = async { restorer.restore(Backup(backupExtensionStores = listOf(store("Store"))), options) }
            reached.await()
            running.cancelAndJoin()
        }
        assertEquals(emptyList<Any>(), (restorer.field("errors") as Collection<*>).toList())
    }

    private companion object {
        const val EACH = 2_000
    }
}
