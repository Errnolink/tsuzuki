package eu.kanade.tachiyomi.ui.updates

import dev.errnolink.tsuzuki.ui.updates.UpdatesCategoryChoice
import dev.errnolink.tsuzuki.ui.updates.UpdatesCategoryFilter
import eu.kanade.tachiyomi.data.download.DownloaderFixture
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

/** The Updates list asks for a merged title, whose chapters are saved under its sources. */
class UpdatesMergedDownloadTest : DownloaderFixture() {
    private fun update(chapterId: Long) = UpdatesWithRelations(
        mangaId = 99,
        ogMangaTitle = "Merged",
        chapterId = chapterId,
        chapterName = "Ch.$chapterId",
        scanlator = null,
        chapterUrl = "$chapterId",
        read = false,
        bookmark = false,
        lastPageRead = 0,
        sourceId = MERGED_SOURCE_ID,
        dateFetch = 0,
        coverData = MangaCover(99, MERGED_SOURCE_ID, true, null, 0),
    )

    @Test
    fun `a saved chapter of a merged title shows as downloaded`() {
        val customInfo = mockk<GetCustomMangaInfo>()
        every { customInfo.get(any()) } returns null
        Injekt.addSingleton(customInfo)
        every { cache.changes } returns MutableStateFlow(Unit)
        every { cache.isChapterDownloaded(any(), any(), any(), any(), any(), any()) } returns false
        every { cache.getDownloadedChapterIds(any(), any(), any()) } returns emptySet()
        every { cache.getDownloadedChapterIds(any(), "Manga 2", 2) } answers {
            firstArg<List<Chapter>>().map { it.id }.filter { it == 21L }.toSet()
        }
        val merged = manga(1).copy(id = 99, ogTitle = "Merged", source = MERGED_SOURCE_ID)
        val updates = listOf(update(10), update(21))
        val off = TestPreference(TriState.DISABLED)

        val model = UpdatesScreenModel(
            sourceManager = mockk(relaxed = true),
            downloadManager = manager(),
            downloadCache = cache,
            updateChapter = mockk(),
            setReadStatus = mockk(),
            getUpdates = mockk<GetUpdates> { every { subscribe(any(), any(), any(), any(), any()) } returns flowOf(updates) },
            getManga = mockk<GetManga> { coEvery { await(99) } returns merged },
            getChapter = mockk<GetChapter> { coEvery { await(any()) } answers { chapter(firstArg()) } },
            libraryPreferences = mockk<LibraryPreferences> {
                every { lastUpdatedTimestamp() } returns TestPreference(0L)
                every { swipeToStartAction() } returns TestPreference(LibraryPreferences.ChapterSwipeAction.Disabled)
                every { swipeToEndAction() } returns TestPreference(LibraryPreferences.ChapterSwipeAction.Disabled)
            },
            updatesPreferences = mockk<UpdatesPreferences> {
                every { filterDownloaded() } returns off
                every { filterUnread() } returns off
                every { filterStarted() } returns off
                every { filterBookmarked() } returns off
                every { filterExcludedScanlators() } returns TestPreference(false)
            },
            readerPreferences = mockk<ReaderPreferences> { every { preserveReadingPosition() } returns TestPreference(false) },
            categoryFilter = mockk<UpdatesCategoryFilter> {
                every { shownTitles } returns flowOf(null)
                every { choice } returns flowOf(UpdatesCategoryChoice(emptySet(), emptySet()))
            },
        )
        wait("the list is there") { model.state.value.items.size == 2 }
        assertEquals(
            mapOf(10L to Download.State.NOT_DOWNLOADED, 21L to Download.State.DOWNLOADED),
            model.state.value.items.associate { it.update.chapterId to it.downloadStateProvider() },
        )
    }
}
