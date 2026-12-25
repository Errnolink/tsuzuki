package mihon.domain.source.interactor

import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

class UpdateMangaFromRemoteTest {

    private val manga = Manga.create().copy(id = 1L, source = 2L, url = "/manga/1", ogTitle = "Title")

    private val mangaRepository = mockk<MangaRepository> {
        coEvery { update(any()) } returns true
        coEvery { getMangaById(any()) } returns manga
    }
    private val chapterRepository = mockk<ChapterRepository> {
        coEvery { getChapterByMangaId(any(), any()) } returns emptyList()
    }
    private val syncChaptersWithSource = mockk<SyncChaptersWithSource> {
        coEvery { await(any(), any(), any(), any(), any()) } returns emptyList()
    }

    private val updateMangaFromRemote = UpdateMangaFromRemote(
        sourceManager = mockk(),
        chapterRepository = chapterRepository,
        mangaRepository = mangaRepository,
        syncChaptersWithSource = syncChaptersWithSource,
        coverCache = mockk<CoverCache>(relaxed = true),
        libraryPreferences = mockk(relaxed = true),
        downloadManager = mockk<DownloadManager>(relaxed = true),
    )

    @Test
    fun `an Error from the extension is returned as the failure instead of thrown`() = runBlocking<Unit> {
        // Like an extension calling TODO(). Callers such as adding a title to the library from browse only read the
        // result, so a thrown Error crashed the app.
        val error = NotImplementedError("manga details")
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), any(), any()) } throws error
        }

        updateMangaFromRemote(source, manga, fetchDetails = true, fetchChapters = true).exceptionOrNull() shouldBe error
    }
}
