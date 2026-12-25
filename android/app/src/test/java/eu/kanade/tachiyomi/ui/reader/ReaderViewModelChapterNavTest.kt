package eu.kanade.tachiyomi.ui.reader

import androidx.lifecycle.SavedStateHandle
import dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelChapterNavTest {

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

    private fun makeChapter(id: Long, pageCount: Int, lastPageRead: Int = 0): ReaderChapter {
        val db = ChapterImpl().apply {
            this.id = id
            this.manga_id = 1L
            this.url = "/ch/$id"
            this.name = "Chapter $id"
            this.last_page_read = lastPageRead
        }
        return ReaderChapter(db).apply {
            val pages = List(pageCount) { idx ->
                ReaderPage(idx, "u$idx", "i$idx").also { it.chapter = this }
            }
            this.state = ReaderChapter.State.Loaded(pages)
            this.pageLoader = object : PageLoader() {
                override var isLocal: Boolean = true
                override suspend fun getPages(): List<ReaderPage> = pages
            }
            this.requestedPage = lastPageRead
        }
    }

    private fun createViewModel(
        getManga: tachiyomi.domain.manga.interactor.GetManga = mockk(relaxed = true),
    ): ReaderViewModel {
        val store = InMemoryPreferenceStore()
        return ReaderViewModel(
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
            getManga = getManga,
            getChaptersByMangaId = mockk(relaxed = true),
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
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = ReaderViewModel::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun stateFlow(vm: ReaderViewModel): MutableStateFlow<ReaderViewModel.State> {
        val field = ReaderViewModel::class.java.getDeclaredField("mutableState")
        field.isAccessible = true
        return field.get(vm) as MutableStateFlow<ReaderViewModel.State>
    }

    @Test
    fun `ChapterNavTarget End lands on last page and Start lands on page 0`() = runBlocking {
        val vm = createViewModel()
        val prev = makeChapter(1L, pageCount = 12, lastPageRead = 4)
        val curr = makeChapter(2L, pageCount = 10, lastPageRead = 3)
        val next = makeChapter(3L, pageCount = 8, lastPageRead = 5)
        val loader = mockk<ChapterLoader>()
        coEvery { loader.loadChapter(any(), any()) } returns Unit

        setField(vm, "loader", loader)
        setField(vm, "chapterList", listOf(prev, curr, next))
        val initialChapters = ViewerChapters(currChapter = curr, prevChapter = prev, nextChapter = next).apply {
            ref()
        }
        stateFlow(vm).value = ReaderViewModel.State(
            viewerChapters = initialChapters,
            currentPage = 3,
        )

        assertTrue(vm.loadPreviousChapter(ChapterNavTarget.End))
        assertEquals(1L, vm.state.value.currentChapter?.chapter?.id)
        assertEquals(11, vm.state.value.currentChapter?.requestedPage)

        assertTrue(vm.loadNextChapter(ChapterNavTarget.Start))
        assertEquals(2L, vm.state.value.currentChapter?.chapter?.id)
        assertEquals(0, vm.state.value.currentChapter?.requestedPage)

        assertTrue(vm.loadNextChapter(ChapterNavTarget.Resume))
        assertEquals(3L, vm.state.value.currentChapter?.chapter?.id)
        assertEquals(5, vm.state.value.currentChapter?.requestedPage)
    }

    @Test
    fun `failed loadAdjacent returns false and preserves current chapter and page`() = runBlocking {
        val vm = createViewModel()
        val curr = makeChapter(2L, pageCount = 10, lastPageRead = 6)
        val next = makeChapter(3L, pageCount = 8, lastPageRead = 0)
        val loader = mockk<ChapterLoader>()
        coEvery { loader.loadChapter(next, any()) } throws IllegalStateException("Offline")

        setField(vm, "loader", loader)
        setField(vm, "chapterList", listOf(curr, next))
        stateFlow(vm).value = ReaderViewModel.State(
            viewerChapters = ViewerChapters(currChapter = curr, prevChapter = null, nextChapter = next),
            currentPage = 6,
        )

        val ok = vm.loadNextChapter(ChapterNavTarget.Start)
        assertFalse(ok)
        assertEquals(2L, vm.state.value.currentChapter?.chapter?.id)
        assertEquals(6, vm.state.value.currentPage)
        assertFalse(vm.state.value.isLoadingAdjacentChapter)
    }

    @Test
    fun `initialLoadError keeps needsInit true for retry and clears cleanly`() {
        val vm = createViewModel()
        assertTrue(vm.needsInit())

        vm.setInitialLoadError(IllegalStateException("HTTP 403 Cloudflare"))
        assertEquals("HTTP 403 Cloudflare", vm.state.value.initialLoadError)
        assertTrue(vm.needsInit(), "needsInit must remain true while viewerChapters is null so Retry works")

        vm.clearInitialLoadError()
        assertNull(vm.state.value.initialLoadError)
    }

    /** Records what a chapter is asked to fetch ahead. */
    private class RecordingLoader(private val chapter: ReaderChapter) : PageLoader() {
        val calls = mutableListOf<String>()
        override var isLocal: Boolean = false
        override suspend fun getPages(): List<ReaderPage> = chapter.pages!!
        override fun prefetchInitialPage(page: ReaderPage) {
            calls += "prefetch ${page.index}"
        }
        override fun cancelPrefetch() {
            calls += "cancel"
        }
        override fun resumePrefetch() {
            calls += "resume"
        }
    }

    private fun readerOn(curr: ReaderChapter, next: ReaderChapter, loads: Boolean = true): ReaderViewModel {
        val vm = createViewModel()
        val loader = mockk<ChapterLoader>()
        if (loads) {
            coEvery { loader.loadChapter(any(), any()) } returns Unit
        } else {
            coEvery { loader.loadChapter(any(), any()) } throws IllegalStateException("Offline")
        }
        setField(vm, "loader", loader)
        setField(vm, "chapterList", listOf(curr, next))
        stateFlow(vm).value = ReaderViewModel.State(
            viewerChapters = ViewerChapters(curr, null, next).apply { ref() },
        )
        return vm
    }

    @Test
    fun `changing chapter stops what the old one fetched ahead and coming back resumes it`() = runBlocking {
        val curr = makeChapter(2L, pageCount = 10)
        val next = makeChapter(3L, pageCount = 8, lastPageRead = 5)
        val old = RecordingLoader(curr).also { curr.pageLoader = it }
        val new = RecordingLoader(next).also { next.pageLoader = it }
        val vm = readerOn(curr, next)

        assertTrue(vm.loadNextChapter())
        assertEquals(listOf("cancel"), old.calls)
        assertEquals(listOf("prefetch 5", "resume"), new.calls)

        assertTrue(vm.loadPreviousChapter())
        assertEquals("cancel", new.calls.last())
        assertEquals(listOf("cancel", "prefetch 0", "resume"), old.calls)
    }

    @Test
    fun `a chapter that does not load leaves the prefetching of the open one alone`() = runBlocking {
        val curr = makeChapter(2L, pageCount = 10)
        val next = makeChapter(3L, pageCount = 8)
        val old = RecordingLoader(curr).also { curr.pageLoader = it }
        val vm = readerOn(curr, next, loads = false)

        assertFalse(vm.loadNextChapter())
        assertEquals(emptyList<String>(), old.calls)
    }

    @Test
    fun `scrolling into a chapter does not fetch the page it was left on last time`() = runBlocking {
        val curr = makeChapter(2L, pageCount = 10)
        val next = makeChapter(3L, pageCount = 8, lastPageRead = 5)
        val new = RecordingLoader(next).also { next.pageLoader = it }
        val vm = readerOn(curr, next)

        ReaderViewModel::class.java.getDeclaredMethod("loadNewChapter", ReaderChapter::class.java)
            .apply { isAccessible = true }
            .invoke(vm, next)
        kotlinx.coroutines.withTimeout(5_000) {
            while (vm.state.value.currentChapter !== next) kotlinx.coroutines.delay(5)
        }
        assertEquals(listOf("resume"), new.calls, "The viewer asks for the page on screen itself")
    }

    @Test
    fun `an activity recreated during the first load waits for that load instead of starting another`() = runBlocking {
        val getManga = mockk<tachiyomi.domain.manga.interactor.GetManga>()
        val loads = java.util.concurrent.atomic.AtomicInteger()
        coEvery { getManga.await(any<Long>()) } coAnswers {
            loads.incrementAndGet()
            kotlinx.coroutines.delay(100)
            null
        }
        val vm = createViewModel(getManga)
        val results = listOf(async { vm.init(1L, 2L, null) }, async { delay(30); vm.init(1L, 2L, null) }).awaitAll()
        assertEquals(1, loads.get())
        assertEquals(listOf(false, false), results.map { it.getOrThrow() })

        vm.init(1L, 2L, null)
        assertEquals(2, loads.get(), "Retry after a finished load starts again")
    }

    @Test
    fun `a chapter picked in the dialog opens on its own page and not on the page of the old one`() = runBlocking {
        val curr = makeChapter(2L, pageCount = 20, lastPageRead = 14)
        val next = makeChapter(3L, pageCount = 8, lastPageRead = 2)
        val vm = readerOn(curr, next)
        val position = ReaderViewModel::class.java.getDeclaredField("position").apply { isAccessible = true }.get(vm) as ReaderPosition
        position.save(2L, 14)

        vm.loadNewChapterFromDialog(next.chapter.toDomainChapter()!!)
        kotlinx.coroutines.withTimeout(5_000) {
            while (vm.state.value.currentChapter !== next) delay(5)
        }
        assertEquals(2, next.requestedPage)
        assertEquals(2, position.initialPage(3L, 2L, 14), "A reader made again must not open at page 14 of the new chapter")
    }
}
