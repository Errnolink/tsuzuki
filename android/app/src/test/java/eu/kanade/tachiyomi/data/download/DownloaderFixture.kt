package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.SharedPreferences
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.download.DownloadProgress
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/**
 * A real [Downloader] over fake sources and a fake store. Chapter 21 is the second chapter of manga 2, which comes from
 * source 2.
 */
abstract class DownloaderFixture {
    /** What reached the sources: `+10` when a chapter begins, `-10` when it was stopped. */
    protected val events = CopyOnWriteArrayList<String>()
    /** Runs while a chapter reports its failure. */
    @Volatile protected var onError: () -> Unit = {}

    /** What the reader was told went wrong. */
    protected val errors = CopyOnWriteArrayList<String>()

    /** The progress the notification had, one after the other. */
    protected val shown = CopyOnWriteArrayList<DownloadProgress>()
    protected val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    protected val stored = ConcurrentHashMap<String, Any>()
    protected val pausedByReader = TestPreference(false)
    protected val paused = TestPreference(emptySet<String>())
    protected val sources = listOf(source(1), source(2))
    protected val loaded by lazy { MutableStateFlow<List<HttpSource>>(sources) }
    protected val goneMangas = mutableSetOf<Long>()
    protected val goneChapters = mutableSetOf<Long>()
    protected lateinit var context: Context
    protected lateinit var provider: DownloadProvider
    protected val cache = mockk<DownloadCache>(relaxed = true)
    protected val chapterCache = mockk<ChapterCache>(relaxed = true) { every { isImageInCache(any()) } returns false }

    /** Where chapters are written to. Called on the thread that downloads. */
    @Volatile protected var mangaDir: () -> Result<UniFile> = { Result.success(mockk(relaxed = true)) }

    /** The page list a source gives. Without one the source never answers. */
    @Volatile protected var pages: (suspend (chapter: String) -> List<Page>)? = null
    protected val downloaders = mutableListOf<Downloader>()

    protected fun source(id: Long) = mockk<HttpSource>(relaxed = true) {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        coEvery { getPageList(any()) } coAnswers {
            val chapter = firstArg<SChapter>().url
            events += "+$chapter"
            pages?.let { return@coAnswers it(chapter) }
            if (chapter in failing) throw IllegalStateException("no pages")
            try {
                awaitCancellation()
            } finally {
                // A page that is being written ends late.
                withContext(NonCancellable) { delay(60) }
                events += "-$chapter"
            }
            emptyList<Page>()
        }
    }

    protected fun manga(source: Long) = Manga.create().copy(id = source, ogTitle = "Manga $source", source = source)
    protected fun chapter(id: Long) = Chapter.create().copy(id = id, mangaId = id / 10, url = "$id", name = "Ch.$id", sourceOrder = -id)

    @BeforeEach
    fun setUpDownloader() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<Json>(Json)
        val sourceManager = mockk<SourceManager>()
        every { sourceManager.get(any()) } answers { loaded.value.firstOrNull { it.id == firstArg<Long>() } }
        every { sourceManager.sources } returns loaded
        Injekt.addSingleton(sourceManager)
        Injekt.addSingleton(mockk<GetManga> { coEvery { await(any()) } answers { manga(firstArg<Long>()).takeIf { it.id !in goneMangas } } })
        Injekt.addSingleton(mockk<GetChapter> { coEvery { await(any()) } answers { chapter(firstArg<Long>()).takeIf { it.id !in goneChapters } } })
        Injekt.addSingleton(chapterCache)
        Injekt.addSingleton(
            mockk<DownloadPreferences>(relaxed = true) {
                every { pausedSources() } returns paused
                every { pausedByReader() } returns pausedByReader
                every { includeChapterUrlHash() } returns TestPreference(false)
                every { parallelSourceLimit() } returns TestPreference(5)
                every { parallelPageLimit() } returns TestPreference(4)
                every { splitTallImages() } returns TestPreference(false)
                every { saveChaptersAsCBZ() } returns TestPreference(false)
            },
        )
        Injekt.addSingleton(mockk<GetCategories>(relaxed = true))
        Injekt.addSingleton(mockk<GetTracks>(relaxed = true))
        Injekt.addSingleton(
            mockk<SourcePreferences>(relaxed = true) { every { dataSaverDownloader() } returns TestPreference(false) },
        )
        mockkObject(DownloadJob.Companion, DiskUtil)
        every { DownloadJob.start(any(), any()) } just runs
        every { DownloadJob.stop(any()) } just runs
        every { DownloadJob.protect(any()) } just runs
        every { DiskUtil.getAvailableStorageSpace(any<UniFile>()) } returns -1L
        every { DownloadJob.isRunning(any()) } returns true
        mockkConstructor(DownloadNotifier::class)
        every { anyConstructed<DownloadNotifier>().onError(any(), any(), any(), any()) } answers {
            errors += firstArg<String?>().toString()
            onError()
        }
        every { anyConstructed<DownloadNotifier>().onProgressChange(any(), any()) } answers {
            secondArg<() -> DownloadProgress?>()()?.let(shown::add)
        }
        every { anyConstructed<DownloadNotifier>().onPaused() } just runs
        every { anyConstructed<DownloadNotifier>().onWaiting(any()) } returns mockk()
        every { anyConstructed<DownloadNotifier>().onWarning(any(), any(), any(), any()) } just runs
        every { anyConstructed<DownloadNotifier>().onComplete() } just runs
        every { anyConstructed<DownloadNotifier>().dismissPaused() } just runs
        every { anyConstructed<DownloadNotifier>().dismissProgress() } just runs
    }

    @AfterEach
    fun tearDownDownloader() {
        downloaders.forEach { it.pause() }
        Dispatchers.resetMain()
        unmockkAll()
        Injekt = InjektScope(DefaultRegistrar())
    }

    private fun newApp() {
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { stored[firstArg()] = secondArg<String>(); editor }
        every { editor.remove(any()) } answers { stored.remove(firstArg<String>()); editor }
        every { editor.clear() } answers { stored.clear(); editor }
        val preferences = mockk<SharedPreferences>(relaxed = true) {
            every { all } answers { stored.toMap() }
            every { edit() } returns editor
        }
        context = mockk(relaxed = true) { every { getSharedPreferences(any(), any()) } returns preferences }
        val library = mockk<LibraryPreferences> { every { disallowNonAsciiFilenames() } returns TestPreference(false) }
        provider = spyk(DownloadProvider(context, mockk(relaxed = true), library, Injekt.getInstance(DownloadPreferences::class.java)))
        every { provider.getMangaDir(any(), any()) } answers { mangaDir() }
        coEvery { provider.findDownloadedChapterIds(any(), any(), any()) } returns emptySet()
    }

    /** The app starts: a new downloader over the same storage. */
    protected fun downloader(): Downloader {
        newApp()
        return Downloader(context, provider, cache, Injekt.getInstance(SourceManager::class.java)).also(downloaders::add)
    }

    /** The same with the manager the screens use. */
    protected fun manager(): DownloadManager {
        newApp()
        val manager = DownloadManager(context, provider, cache, mockk(relaxed = true))
        downloaders += DownloadManager::class.java.getDeclaredField("downloader").apply { isAccessible = true }.get(manager) as Downloader
        return manager
    }

    protected fun Downloader.queue(vararg ids: Long) = runBlocking {
        ids.groupBy { it / 10 }.forEach { (source, chapters) -> queueChapters(manga(source), chapters.map(::chapter), autoStart = false) }
    }

    protected fun Downloader.status(id: Long) = queueState.value.first { it.chapter.id == id }.status

    protected fun wait(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "$what, but: $events" }
            Thread.sleep(5)
        }
    }
}
