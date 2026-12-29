package eu.kanade.tachiyomi.data.download

import android.app.Application
import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** An installed source and the stored stub of a removed one with the same name share one download folder. */
class DownloadCacheSharedNameTest {

    @TempDir
    lateinit var cacheDir: File

    private val uris = ConcurrentHashMap<String, Uri>()
    private val folders = ConcurrentHashMap<String, UniFile>()
    private val chapter = Chapter.create().copy(id = 1L, name = "Chapter 1", url = "/1")

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(mockk<Application>(relaxed = true))
        Injekt.addSingleton(mockk<DownloadPreferences> { every { downloadCacheRenewInterval() } returns TestPreference(1) })
        mockkStatic(Uri::class, UniFile::class)
        every { Uri.parse(any()) } answers { uri(firstArg()) }
        every { UniFile.fromUri(any(), any()) } answers { folders.getValue(secondArg<Uri>().toString()) }
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        Injekt = InjektScope(DefaultRegistrar())
    }

    private fun uri(path: String) = uris.getOrPut(path) { mockk { every { this@mockk.toString() } returns path } }

    private fun folder(path: String, vararg children: UniFile): UniFile {
        val folder = mockk<UniFile>(relaxed = true)
        every { folder.uri } returns uri(path)
        every { folder.name } returns path.substringAfterLast('/')
        every { folder.isDirectory } returns true
        every { folder.listFiles() } returns arrayOf(*children)
        folders[path] = folder
        return folder
    }

    private fun cache(root: UniFile = folder("/d", folder("/d/Site (EN)", folder("/d/Site (EN)/Title", folder("/d/Site (EN)/Title/Chapter 1"))))): DownloadCache {
        every { root.exists() } returns true
        val installed = mockk<HttpSource> { every { id } returns INSTALLED }
        val provider = mockk<DownloadProvider> {
            every { getSourceDirName(any<Source>()) } returns "Site (EN)"
            every { getMangaDirName(any()) } answers { firstArg() }
            every { getValidChapterDirNames(any(), any(), any()) } answers { listOf(firstArg()) }
        }
        val sourceManager = mockk<SourceManager> {
            every { isInitialized } returns MutableStateFlow(true)
            every { getVisibleOnlineSources() } returns listOf(installed)
            every { getStubSources() } returns listOf(StubSource(REMOVED, "en", "Site"))
        }
        val storage = mockk<StorageManager> {
            every { getDownloadsDirectory() } returns root
            every { changes } returns MutableSharedFlow()
        }
        val context = mockk<Context> { every { cacheDir } returns this@DownloadCacheSharedNameTest.cacheDir }
        val extensions = mockk<ExtensionManager> { every { isInitialized } returns MutableStateFlow(true) }
        return DownloadCache(context, provider, sourceManager, lazyOf(extensions), storage)
    }

    private fun DownloadCache.downloaded(source: Long) = getDownloadedChapterIds(listOf(chapter), "Title", source)

    private fun wait(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { what }
            Thread.sleep(10)
        }
    }

    @Test
    fun `both find their downloads, counted once`() {
        val cache = cache()

        wait("one of the two finds the chapter") {
            cache.downloaded(INSTALLED).isNotEmpty() || cache.downloaded(REMOVED).isNotEmpty()
        }

        assertEquals(setOf(1L), cache.downloaded(INSTALLED))
        assertEquals(setOf(1L), cache.downloaded(REMOVED))
        assertEquals(1, cache.getTotalDownloadCount())
    }

    @Test
    fun `reopening with a different empty download folder never reports the previous files`() {
        val first = cache()
        wait("initial folder read") { first.downloaded(INSTALLED).isNotEmpty() }
        val index = File(cacheDir, "dl_index_cache_v3")
        wait("old index persisted") { index.length() > 0 }
        val root = folder("/new")
        val reopened = cache(root)
        io.mockk.verify(timeout = 3000, atLeast = 1) { UniFile.fromUri(any(), any()) }
        wait("stored index inspected") { !index.exists() || reopened.getTotalDownloadCount() != 0 }
        assertEquals(0, reopened.getTotalDownloadCount())
    }

    @Test
    fun `a chapter removed after a restart of the app is gone for both`() {
        val index = File(cacheDir, "dl_index_cache_v3")
        val first = cache()
        wait("the folders are read") { first.downloaded(INSTALLED).isNotEmpty() && first.downloaded(REMOVED).isNotEmpty() }
        wait("the index is written") { index.length() > 0 }

        val cache = cache()
        wait("the index is read") { cache.downloaded(INSTALLED).isNotEmpty() && cache.downloaded(REMOVED).isNotEmpty() }
        // Until its first read of the folders is over, the cache may still replace what it holds
        Thread.sleep(300)
        runBlocking { cache.removeChapter(chapter, Manga.create().copy(ogTitle = "Title", source = INSTALLED)) }

        assertTrue(cache.downloaded(INSTALLED).isEmpty())
        assertTrue(cache.downloaded(REMOVED).isEmpty())
    }

    private companion object {
        const val INSTALLED = 1L
        const val REMOVED = 2L
    }
}
