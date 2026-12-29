package eu.kanade.tachiyomi.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import eu.kanade.domain.source.interactor.GetIncognitoState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelProgressOrderTest {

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

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `exit drains turns in order and preserves completion after the chapter is released`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val startedFirst = CompletableDeferred<Unit>()
        val recorded = CopyOnWriteArrayList<ChapterUpdate>()
        val flushed = CompletableDeferred<List<ChapterUpdate>>()
        val history = mockk<UpsertHistory>()
        coEvery { history.await(any()) } coAnswers {
            if (startedFirst.isCompleted) flushed.complete(recorded.toList())
            Unit
        }
        val updateChapter = mockk<UpdateChapter>(relaxed = true)
        coEvery { updateChapter.await(any<ChapterUpdate>()) } coAnswers {
            val update = firstArg<ChapterUpdate>()
            val page = update.lastPageRead!!
            if (page == 1L) {
                startedFirst.complete(Unit)
                gate.await()
            }
            recorded += update
        }
        val incognito = mockk<GetIncognitoState>()
        every { incognito.await(any()) } returns false

        val store = MutableTestPreferenceStore()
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
            trackPreferences = TrackPreferences(store).apply { autoUpdateTrack().set(false) },
            trackChapter = mockk(relaxed = true),
            getManga = mockk(relaxed = true),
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

        val chapterDb = ChapterImpl().apply {
            id = 10L
            manga_id = 1L
            url = "/ch/10"
            name = "Ch 10"
            last_page_read = 0
        }
        val chapter = ReaderChapter(chapterDb).apply {
            val pages = List(3) { idx -> ReaderPage(idx, "u$idx", "i$idx").also { it.chapter = this } }
            state = ReaderChapter.State.Loaded(pages)
            pageLoader = object : PageLoader() {
                override var isLocal: Boolean = true
                override suspend fun getPages(): List<ReaderPage> = pages
            }
        }
        val stateField = ReaderViewModel::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        (stateField.get(vm) as MutableStateFlow<ReaderViewModel.State>).value = ReaderViewModel.State(
            manga = Manga.create().copy(id = 1L, source = 42L),
            viewerChapters = ViewerChapters(currChapter = chapter, prevChapter = null, nextChapter = null).apply { ref() },
            currentPage = 1,
        )

        val pages = chapter.pages!!
        vm.restartReadTimer()
        try {
            vm.onPageSelected(pages[1], "2/3", hasExtraPage = false)
            withTimeout(5000) { startedFirst.await() }
            vm.onPageSelected(pages[2], "3/3", hasExtraPage = false)
            vm.onActivityFinish()
            vm.viewModelScope.cancel()
            ReaderViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(vm)
        } finally {
            gate.complete(Unit)
        }

        val writes = withTimeout(5000) { flushed.await() }
        assertEquals(listOf(1L, 2L), writes.map { it.lastPageRead })
        assertEquals(listOf(false, true), writes.map { it.read })
    }
}
