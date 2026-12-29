package eu.kanade.tachiyomi.ui.reader

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import tachiyomi.domain.chapter.interactor.UpdateChapter
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import eu.kanade.domain.source.interactor.GetIncognitoState
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.Manga
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import dev.errnolink.tsuzuki.reader.ReaderSyncEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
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
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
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
        history: UpsertHistory = mockk(relaxed = true),
        incognito: GetIncognitoState = mockk(relaxed = true),
        downloads: DownloadManager = mockk(relaxed = true),
        updateChapter: UpdateChapter = mockk(relaxed = true),
        deleteAfterReading: Boolean = false,
        tracker: TrackChapter? = null,
    ): ReaderViewModel {
        val store = MutableTestPreferenceStore()
        return ReaderViewModel(
            savedState = SavedStateHandle(),
            sourceManager = mockk(relaxed = true),
            downloadManager = downloads,
            downloadProvider = mockk(relaxed = true),
            tempFileManager = mockk(relaxed = true),
            imageSaver = mockk(relaxed = true),
            readerPreferences = ReaderPreferences(store),
            basePreferences = BasePreferences(mockk(relaxed = true), store),
            downloadPreferences = DownloadPreferences(store).apply {
                if (deleteAfterReading) removeAfterReadSlots().set(0)
            },
            trackPreferences = TrackPreferences(store).apply { autoUpdateTrack().set(tracker != null) },
            trackChapter = tracker ?: mockk(relaxed = true),
            getManga = getManga,
            getChaptersByMangaId = mockk(relaxed = true),
            getNextChapters = mockk(relaxed = true),
            upsertHistory = history,
            updateChapter = updateChapter,
            setMangaViewerFlags = mockk(relaxed = true),
            getIncognitoState = incognito,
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
    fun `a few pages put a chapter in history before any pause or exit`() = runBlocking {
        val writes = mutableListOf<HistoryUpdate>()
        val history = mockk<UpsertHistory>()
        coEvery { history.await(any()) } coAnswers { writes += firstArg<HistoryUpdate>() }
        val turned = CompletableDeferred<Unit>()
        val updates = mockk<UpdateChapter>(relaxed = true)
        coEvery { updates.await(any()) } coAnswers {
            if (firstArg<tachiyomi.domain.chapter.model.ChapterUpdate>().lastPageRead == 2L) turned.complete(Unit)
            Unit
        }
        val vm = createViewModel(history = history, updateChapter = updates)
        val chapter = makeChapter(2L, 10)
        stateFlow(vm).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 43L),
            viewerChapters = ViewerChapters(chapter, null, null),
        )
        setField(vm, "chapterReadStartTime", System.currentTimeMillis() - 60_000L)
        val pages = chapter.pages!!
        repeat(3) { vm.onPageSelected(pages[it], "${it + 1}/10", false) }
        withTimeout(5_000) { turned.await() }
        assertEquals(listOf(2L), writes.map { it.chapterId })

        vm.flushReaderState(ReaderSyncEvent.Pause).join()
        vm.flushReaderState(ReaderSyncEvent.Exit).join()
        assertTrue(writes.sumOf { it.sessionReadDuration } in 60_000L until 120_000L)
    }

    @Test
    fun `private reading never writes progress or history on turns pause or exit`() = runBlocking {
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } returns true
        val history = mockk<UpsertHistory>(relaxed = true)
        val progress = mockk<UpdateChapter>(relaxed = true)
        val vm = createViewModel(history = history, incognito = incognito, updateChapter = progress)
        val chapter = makeChapter(2L, 10)
        stateFlow(vm).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 42L),
            viewerChapters = ViewerChapters(chapter, null, null),
        )
        vm.onPageSelected(chapter.pages!![2], "3/10", false)
        vm.flushReaderState(ReaderSyncEvent.Pause).join()
        vm.flushReaderState(ReaderSyncEvent.Exit).join()
        assertEquals(0, chapter.chapter.last_page_read)
        coVerify(exactly = 0) { progress.await(any()) }
        coVerify(exactly = 0) { history.await(any()) }
    }

    private fun twoChapters(vm: ReaderViewModel): Pair<ReaderChapter, ReaderChapter> {
        val curr = makeChapter(2L, 10)
        val next = makeChapter(3L, 8)
        val loader = mockk<ChapterLoader>()
        coEvery { loader.loadChapter(any(), any()) } returns Unit
        setField(vm, "loader", loader)
        setField(vm, "chapterList", listOf(curr, next))
        stateFlow(vm).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 43L),
            viewerChapters = ViewerChapters(curr, null, next).apply { ref() },
        )
        return curr to next
    }

    @Test
    fun `a chapter changed by hand in private stays out of history after private mode ends`() = runBlocking {
        var private = true
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } answers { private }
        val history = mockk<UpsertHistory>(relaxed = true)
        for (turnsPage in listOf(false, true)) {
            private = true
            val vm = createViewModel(history = history, incognito = incognito)
            val (_, next) = twoChapters(vm)
            vm.restartReadTimer()
            assertTrue(vm.loadNextChapter())
            if (turnsPage) vm.onPageSelected(next.pages!![0], "1/8", false)
            private = false
            vm.flushReaderState(ReaderSyncEvent.Exit).join()
        }
        coVerify(exactly = 0) { history.await(any()) }
    }

    @Test
    fun `a page turned in private is not saved when private mode ends before the write`() = runBlocking {
        var private = false
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } answers { private }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val saved = mutableListOf<Long?>()
        val progress = mockk<UpdateChapter>(relaxed = true)
        coEvery { progress.await(any()) } coAnswers {
            saved += firstArg<tachiyomi.domain.chapter.model.ChapterUpdate>().lastPageRead
            entered.complete(Unit)
            release.await()
        }
        val vm = createViewModel(incognito = incognito, updateChapter = progress)
        val (curr, _) = twoChapters(vm)
        vm.onPageSelected(curr.pages!![1], "2/10", false)
        withTimeout(5_000) { entered.await() }
        private = true
        vm.onPageSelected(curr.pages!![5], "6/10", false)
        private = false
        release.complete(Unit)
        vm.flushReaderState(ReaderSyncEvent.Exit).join()
        assertEquals(listOf<Long?>(1L), saved)
    }

    @Test
    fun `pages read before private mode begins are saved behind a slow save and nothing private is`() = runBlocking {
        Injekt.addSingleton<Application>(mockk(relaxed = true))
        var private = false
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } answers { private }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val saved = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Long?>>()
        val progress = mockk<UpdateChapter>(relaxed = true)
        coEvery { progress.await(any()) } coAnswers {
            val update = firstArg<tachiyomi.domain.chapter.model.ChapterUpdate>()
            saved += update.id to update.lastPageRead
            entered.complete(Unit)
            release.await()
        }
        val writes = java.util.concurrent.CopyOnWriteArrayList<HistoryUpdate>()
        val history = mockk<UpsertHistory>()
        coEvery { history.await(any()) } coAnswers { writes += firstArg<HistoryUpdate>() }
        val tracker = mockk<TrackChapter>(relaxed = true)
        val vm = createViewModel(history = history, incognito = incognito, updateChapter = progress, tracker = tracker)
        val (curr, next) = twoChapters(vm)
        setField(vm, "chapterReadStartTime", System.currentTimeMillis() - 60_000L)
        vm.onPageSelected(curr.pages!![1], "2/10", false)
        withTimeout(5_000) { entered.await() }
        vm.onPageSelected(curr.pages!!.last(), "10/10", false)
        vm.flushReaderState(ReaderSyncEvent.Pause)
        private = true
        vm.restartReadTimer()
        vm.onPageSelected(curr.pages!![3], "4/10", false)
        assertTrue(vm.loadNextChapter())
        vm.onPageSelected(next.pages!!.last(), "8/8", false)
        release.complete(Unit)
        vm.flushReaderState(ReaderSyncEvent.Exit).join()
        assertEquals(listOf<Pair<Long, Long?>>(2L to 1L, 2L to 9L), saved)
        assertEquals(setOf(2L), writes.map { it.chapterId }.toSet())
        assertTrue(writes.sumOf { it.sessionReadDuration } in 60_000L until 120_000L)
        coVerify(timeout = 3_000, exactly = 1) { tracker.await(any(), any(), any()) }
    }

    @Test
    fun `only a chapter chosen by hand is marked for the strip to jump to`() = runBlocking {
        val vm = createViewModel()
        val (curr, next) = twoChapters(vm)
        assertTrue(vm.loadNextChapter())
        assertEquals(3L, vm.state.value.openedByHand)
        vm.onPageSelected(curr.pages!!.last(), "10/10", false)
        withTimeout(5_000) { while (vm.state.value.currentChapter !== curr) delay(10) }
        assertNull(vm.state.value.openedByHand)
        vm.onPageSelected(next.pages!![0], "1/8", false)
        withTimeout(5_000) { while (vm.state.value.currentChapter !== next) delay(10) }
        assertNull(vm.state.value.openedByHand)
    }

    @Test
    fun `a chapter changed by hand is in history from its first page in both directions`() = runBlocking {
        for (forward in listOf(true, false)) {
            val writes = java.util.concurrent.CopyOnWriteArrayList<Long>()
            val history = mockk<UpsertHistory>()
            coEvery { history.await(any()) } coAnswers { writes += firstArg<HistoryUpdate>().chapterId }
            val turned = CompletableDeferred<Unit>()
            val updates = mockk<UpdateChapter>(relaxed = true)
            coEvery { updates.await(any()) } coAnswers { turned.complete(Unit); Unit }
            val vm = createViewModel(history = history, updateChapter = updates)
            val (first, second) = twoChapters(vm)
            val target = if (forward) second else first
            if (!forward) {
                stateFlow(vm).value = stateFlow(vm).value.copy(
                    viewerChapters = ViewerChapters(second, first, null).apply { ref() },
                )
            }
            vm.restartReadTimer()
            assertTrue(if (forward) vm.loadNextChapter() else vm.loadPreviousChapter())
            vm.onPageSelected(target.pages!![0], "1", false)
            withTimeout(5_000) { turned.await() }
            assertEquals(listOf(first, second).map { it.chapter.id }.toSet(), writes.toSet())
        }
    }

    @Test
    fun `button navigation assigns elapsed time to the chapter actually read`() = runBlocking {
        val writes = mutableListOf<HistoryUpdate>()
        val history = mockk<UpsertHistory>()
        coEvery { history.await(any()) } coAnswers { writes += firstArg<HistoryUpdate>() }
        val vm = createViewModel(history = history)
        val curr = makeChapter(2L, 10)
        val next = makeChapter(3L, 8)
        val loader = mockk<ChapterLoader>()
        coEvery { loader.loadChapter(any(), any()) } returns Unit
        setField(vm, "loader", loader)
        setField(vm, "chapterList", listOf(curr, next))
        stateFlow(vm).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 43L),
            viewerChapters = ViewerChapters(curr, null, next).apply { ref() },
        )
        setField(vm, "chapterReadStartTime", System.currentTimeMillis() - 120_000L)

        assertTrue(vm.loadNextChapter())
        vm.flushReaderState(ReaderSyncEvent.Exit).join()

        assertEquals(listOf(2L, 3L), writes.map { it.chapterId })
        assertTrue(writes.first().sessionReadDuration >= 120_000L)
        assertTrue(writes.last().sessionReadDuration < 120_000L)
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
    fun `exit waits for the final attached chapter to be queued under its owner before draining deletes`() = runBlocking {
        val downloads = mockk<DownloadManager>(relaxed = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Pair<Long, Long?>?>()
        var enqueued: Pair<Long, Long?>? = null
        coEvery { downloads.enqueueChaptersToDelete(any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            enqueued = secondArg<Manga>().id to firstArg<List<tachiyomi.domain.chapter.model.Chapter>>().single().originId
        }
        every { downloads.deletePendingChapters() } answers {
            drained.complete(enqueued)
            Unit
        }
        val vm = createViewModel(downloads = downloads, deleteAfterReading = true)
        val chapter = makeChapter(2L, 4).apply { this.chapter.origin_id = 42L }
        setField(vm, "chapterList", listOf(chapter))
        stateFlow(vm).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 43L),
            viewerChapters = ViewerChapters(chapter, null, null),
        )
        vm.onPageSelected(chapter.pages!!.last(), "4/4", false)
        withTimeout(5000) { entered.await() }
        vm.onActivityFinish()
        try {
            kotlinx.coroutines.withTimeoutOrNull(300) { drained.await() }
        } finally {
            release.complete(Unit)
        }
        assertEquals(1L to 42L, withTimeout(5000) { drained.await() })
    }

    @Test
    fun `the tracker hears of a finished chapter when the reader is gone before the save`() = runBlocking {
        Injekt.addSingleton<Application>(mockk(relaxed = true))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val progress = mockk<UpdateChapter>(relaxed = true)
        coEvery { progress.await(any()) } coAnswers {
            entered.complete(Unit)
            release.await()
        }
        val tracker = mockk<TrackChapter>(relaxed = true)
        val vm = createViewModel(updateChapter = progress, tracker = tracker)
        val (curr, _) = twoChapters(vm)
        vm.onPageSelected(curr.pages!![0], "1/10", false)
        withTimeout(5_000) { entered.await() }
        vm.onPageSelected(curr.pages!!.last(), "10/10", false)
        vm.viewModelScope.cancel()
        release.complete(Unit)
        coVerify(timeout = 3_000, exactly = 1) { tracker.await(any(), 1L, any()) }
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
    fun `incognito follows the loaded source even after an early lookup and a move`() = runBlocking {
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } answers { firstArg<Long?>() == 42L }
        val history = mockk<UpsertHistory>(relaxed = true)
        val vm = createViewModel(history = history, incognito = incognito)
        assertFalse(vm.incognitoMode)
        val state = stateFlow(vm)
        state.value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 42L),
            viewerChapters = ViewerChapters(makeChapter(2L, 5), null, null),
        )
        vm.restartReadTimer()
        vm.flushReaderState(ReaderSyncEvent.Pause).join()
        coVerify(exactly = 0) { history.await(any()) }
        state.value = state.value.copy(manga = Manga.create().copy(id = 2L, source = 43L))
        vm.restartReadTimer()
        vm.flushReaderState(ReaderSyncEvent.Pause).join()
        coVerify(exactly = 1) { history.await(any()) }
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
