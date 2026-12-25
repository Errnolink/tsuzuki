package eu.kanade.tachiyomi.ui.reader.loader

import androidx.lifecycle.SavedStateHandle
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.loader.KomikkuPageLoaderAdapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter as EngineReaderChapter
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderLoadingPerfTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Injekt.addSingleton<DatabaseHandler>(mockk(relaxed = true))
        Injekt.addSingleton(GetConvertedMergeInfo(mockk()))
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun fakePngResponse(url: String, bytes: ByteArray): Response =
        Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody("image/png".toMediaType()))
            .build()

    @Test
    fun `HttpPageLoader promotes current page ahead of lookahead, deduplicates queue, and cancels scrolled-past in-flight download`() = runBlocking {
        val store = InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference("eh_reader_threads", 1, 2),
                InMemoryPreferenceStore.InMemoryPreference("eh_preload_size", 3, 4),
            ),
        )
        val readerPrefs = ReaderPreferences(store)
        val sourcePrefs = SourcePreferences(store)
        val normalPages = TestPageFixtures.generateNormalPages(count = 10)
        val tmpFile = File.createTempFile("reader_b1_test_", ".png").apply {
            writeBytes(normalPages[0])
            deleteOnExit()
        }

        val chapterCache = mockk<ChapterCache>(relaxed = true)
        every { chapterCache.isImageInCache(any()) } returns false
        every { chapterCache.getImageFile(any()) } returns tmpFile

        val startedOrder = CopyOnWriteArrayList<Int>()
        val page0Started = CompletableDeferred<Unit>()
        val page0Cancelled = CompletableDeferred<Boolean>()
        val page5Ready = CompletableDeferred<Unit>()

        val source = mockk<HttpSource>(relaxed = true)
        coEvery { source.getImage(any()) } coAnswers {
            val page = firstArg<Page>()
            startedOrder.add(page.index)
            if (page.index == 0) {
                page0Started.complete(Unit)
                try {
                    delay(10_000)
                } catch (e: CancellationException) {
                    page0Cancelled.complete(true)
                    throw e
                }
            }
            val resp = fakePngResponse(page.imageUrl!!, normalPages[page.index])
            if (page.index == 5) {
                page5Ready.complete(Unit)
            }
            resp
        }

        val chapter = ReaderChapter(
            ChapterImpl().apply {
                id = 500L
                url = "/ch/500"
                name = "Ch 500"
            },
        )
        val pages = normalPages.indices.map { i ->
            ReaderPage(i, "https://example.invalid/p/$i", "https://example.invalid/img/$i.png").apply {
                this.chapter = chapter
            }
        }
        chapter.state = ReaderChapter.State.Loaded(pages)

        val loader = HttpPageLoader(
            chapter = chapter,
            source = source,
            chapterCache = chapterCache,
            readerPreferences = readerPrefs,
            sourcePreferences = sourcePrefs,
        )
        try {
            // Start loading page 0 (occupies the single worker thread)
            val job0 = launch(Dispatchers.IO) { loader.loadPage(pages[0], HttpPageLoader.PRIORITY_NEAR) }
            kotlinx.coroutines.withTimeout(5_000) { page0Started.await() }

            // Queue lookahead pages 1, 2 at low priority, plus duplicate request for page 1
            val job1 = launch(Dispatchers.IO) { loader.loadPage(pages[1], HttpPageLoader.PRIORITY_NEAR) }
            val job1Dup = launch(Dispatchers.IO) { loader.loadPage(pages[1], HttpPageLoader.PRIORITY_NEAR) }
            val job2 = launch(Dispatchers.IO) { loader.loadPage(pages[2], HttpPageLoader.PRIORITY_NEAR) }
            kotlinx.coroutines.withTimeout(5_000) {
                while (loader.queuedCount() < 2) delay(10)
            }
            // Promote current page 5 ahead of queued pages 1 and 2 (also queues lookahead 6, 7, 8)
            val job5 = launch(Dispatchers.IO) { loader.loadPage(pages[5], HttpPageLoader.PRIORITY_CURRENT) }
            kotlinx.coroutines.withTimeout(5_000) {
                while (loader.queuedCount() < 6) delay(10)
            }
            // Deduplication keeps queued entries strictly at the 6 distinct pages (1, 2, 5, 6, 7, 8)
            assertEquals(6, loader.queuedCount(), "Duplicate page requests must not inflate queue")

            // Scroll past page 0 -> cancelling job0 cancels its in-flight HTTP download immediately
            job0.cancelAndJoin()
            assertTrue(kotlinx.coroutines.withTimeout(5_000) { page0Cancelled.await() }, "Scrolled-past in-flight download must be cancelled")
            kotlinx.coroutines.withTimeout(5_000) { page5Ready.await() }

            // Page 5 (PRIORITY_CURRENT) must run immediately after page 0, before lower-priority pages 1 & 2
            assertEquals(listOf(0, 5), startedOrder.take(2))
            assertEquals(Page.State.Queue, pages[0].status, "Cancelled page must reset to Queue for future revisits")

            job1.cancel()
            job1Dup.cancel()
            job2.cancel()
            job5.cancel()
        } finally {
            loader.recycle()
        }
    }

    @Test
    fun `TachiyomiImageDecoder skips CbzCrypto archive probe for 100 standard PNG pages and probes only unknown streams`() {
        var archiveProbeCalls = 0
        val pngFactory = TachiyomiImageDecoder.Factory(
            detectImageType = { tachiyomi.core.common.util.system.ImageUtil.ImageType.PNG },
            detectCoverArchive = {
                archiveProbeCalls++
                false
            },
        )
        val normalPages = TestPageFixtures.generateNormalPages(count = 100)
        for (bytes in normalPages) {
            assertFalse(pngFactory.isApplicable(Buffer().write(bytes)))
        }
        assertEquals(0, archiveProbeCalls, "Standard PNG/JPEG/WebP pages must never trigger second peek for CbzCrypto")

        val unknownFactory = TachiyomiImageDecoder.Factory(
            detectImageType = { null },
            detectCoverArchive = {
                archiveProbeCalls++
                true
            },
        )
        assertTrue(unknownFactory.isApplicable(Buffer().write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))))
        assertEquals(1, archiveProbeCalls)
    }

    @Test
    fun `KomikkuPageLoaderAdapter spawns zero mirror coroutines for 100 ready local pages and half as many for 100 online pages`() {
        val normalPages = TestPageFixtures.generateNormalPages(count = 100)
        val komikkuChapter = ReaderChapter(ChapterImpl().apply { id = 1L; url = "/1"; name = "Ch 1" })
        val engineChapter = EngineReaderChapter(Chapter.create().copy(id = 1L, url = "/1", name = "Ch 1"))

        val localPages = normalPages.mapIndexed { i, bytes ->
            ReaderPage(i, "u$i", "i$i") { ByteArrayInputStream(bytes) }.apply {
                chapter = komikkuChapter
                status = Page.State.Ready
            }
        }
        val localLoader = object : PageLoader() {
            override var isLocal: Boolean = true
            override suspend fun getPages(): List<ReaderPage> = localPages
        }
        val localAdapter = KomikkuPageLoaderAdapter(
            loader = localLoader,
            komikkuPages = localPages,
            engineChapter = engineChapter,
            mirrorDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(0, localAdapter.mirrorCoroutineCount(), "Ready local chapter must spawn 0 mirror coroutines")
        localAdapter.dispose()

        val onlinePages = normalPages.indices.map { i ->
            ReaderPage(i, "u$i", "https://example.invalid/$i.png").apply {
                chapter = komikkuChapter
                status = Page.State.Queue
            }
        }
        val onlineLoader = object : PageLoader() {
            override var isLocal: Boolean = false
            override suspend fun getPages(): List<ReaderPage> = onlinePages
        }
        val onlineAdapter = KomikkuPageLoaderAdapter(
            loader = onlineLoader,
            komikkuPages = onlinePages,
            engineChapter = engineChapter,
            mirrorDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(100, onlineAdapter.mirrorCoroutineCount(), "Online chapter must spawn 1 coroutine per page (down from 2*N = 200)")
        onlineAdapter.dispose()
    }

    @Test
    fun `ReaderViewModel preloadChapterLists issues a single DB query on non-merged manga and loadChapter prefetches initial page`() = runBlocking {
        val store = InMemoryPreferenceStore()
        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        val chapters = List(100) { idx ->
            Chapter.create().copy(
                id = (idx + 1).toLong(),
                mangaId = 99L,
                url = "/ch/${idx + 1}",
                name = "Ch ${idx + 1}",
                chapterNumber = (idx + 1).toDouble(),
                sourceOrder = idx.toLong(),
            )
        }
        coEvery { getChaptersByMangaId.await(99L, applyFilter = true) } returns chapters
        coEvery { getChaptersByMangaId.await(99L, applyFilter = false) } returns chapters

        val vm = ReaderViewModel(
            savedState = SavedStateHandle(),
            sourceManager = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            downloadProvider = mockk(relaxed = true),
            tempFileManager = mockk(relaxed = true),
            imageSaver = mockk(relaxed = true),
            readerPreferences = ReaderPreferences(store),
            basePreferences = BasePreferences(mockk(relaxed = true), store),
            downloadPreferences = DownloadPreferences(store),
            trackPreferences = TrackPreferences(store),
            trackChapter = mockk(relaxed = true),
            getManga = mockk(relaxed = true),
            getChaptersByMangaId = getChaptersByMangaId,
            getNextChapters = mockk(relaxed = true),
            upsertHistory = mockk(relaxed = true),
            updateChapter = mockk(relaxed = true),
            setMangaViewerFlags = mockk(relaxed = true),
            getIncognitoState = mockk(relaxed = true),
            libraryPreferences = LibraryPreferences(store),
            syncPreferences = SyncPreferences(store),
            uiPreferences = UiPreferences(store),
            getFlatMetadataById = mockk(relaxed = true),
            getMergedMangaById = mockk(relaxed = true),
            getMergedReferencesById = mockk(relaxed = true),
            getMergedChaptersByMangaId = mockk(relaxed = true),
        )

        val chapterIdField = ReaderViewModel::class.java.getDeclaredField("chapterId").apply { isAccessible = true }
        chapterIdField.setLong(vm, 1L)

        val manga = Manga.create().copy(id = 99L, source = 1234L, ogTitle = "Fast Open")
        kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
            val suspendMethod = ReaderViewModel::class.java.getDeclaredMethod(
                "preloadChapterLists",
                Manga::class.java,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            suspendMethod.invoke(vm, manga, cont)
        }

        coVerify(exactly = 1) { getChaptersByMangaId.await(99L, applyFilter = true) }
        coVerify(exactly = 0) { getChaptersByMangaId.await(99L, applyFilter = false) }

        // Verify loadChapter calls prefetchInitialPage on the requested initial page
        val prefetched = mutableListOf<Int>()
        val rc = ReaderChapter(ChapterImpl().apply { id = 1L; url = "/ch/1"; name = "Ch 1" }).apply {
            val pages = List(10) { idx -> ReaderPage(idx, "u$idx", "i$idx").also { it.chapter = this } }
            state = ReaderChapter.State.Loaded(pages)
            requestedPage = 3
            pageLoader = object : PageLoader() {
                override var isLocal: Boolean = false
                override suspend fun getPages(): List<ReaderPage> = pages
                override fun prefetchInitialPage(page: ReaderPage) {
                    prefetched.add(page.index)
                }
            }
        }
        val chapterLoader = mockk<ChapterLoader>()
        coEvery { chapterLoader.loadChapter(any(), any()) } returns Unit
        ReaderViewModel::class.java.getDeclaredField("loader").apply { isAccessible = true }.set(vm, chapterLoader)
        ReaderViewModel::class.java.getDeclaredField("chapterList").apply { isAccessible = true }.set(vm, listOf(rc))
        @Suppress("UNCHECKED_CAST")
        val stateFlow = ReaderViewModel::class.java.getDeclaredField("mutableState")
            .apply { isAccessible = true }.get(vm) as MutableStateFlow<ReaderViewModel.State>
        stateFlow.value = ReaderViewModel.State(viewerChapters = ViewerChapters(rc, null, null).apply { ref() })

        assertTrue(vm.loadAdjacent(rc))
        assertEquals(listOf(3), prefetched, "loadChapter must immediately trigger prefetchInitialPage for requestedPage")
    }
}
