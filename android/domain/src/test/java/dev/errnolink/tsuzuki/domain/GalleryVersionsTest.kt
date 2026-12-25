package dev.errnolink.tsuzuki.domain

import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

class GalleryVersionsTest {

    companion object {
        init {
            // A manga in the library asks for the reader's own title
            Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        }
    }

    /** Three versions of a gallery, the newest first as the source lists them. */
    private val versions = (3L downTo 1L).map { number ->
        Chapter.create().copy(id = number, mangaId = 1L, url = "/$number", chapterNumber = number.toDouble(), sourceOrder = 3 - number)
    }

    private suspend fun next(source: Long, versions: List<Chapter> = this.versions): List<Long> {
        val chapters = mockk<GetChaptersByMangaId> { coEvery { await(1L, true) } returns versions }
        val getManga = mockk<GetManga> { coEvery { await(1L) } returns Manga.create().copy(id = 1L, source = source) }
        return GetNextChapters(chapters, mockk(), getManga, mockk()).await(1L).map { it.id }
    }

    @Test
    fun `the newest version is the one to read, and other titles keep their order`() = runTest {
        assertEquals(listOf(3L), next(EH_SOURCE_ID))
        assertEquals(listOf(3L), next(EXH_SOURCE_ID))
        assertEquals(listOf(1L, 2L, 3L), next(5L))
    }

    @Test
    fun `nothing is left once the newest version is read`() = runTest {
        assertEquals(emptyList<Long>(), next(EXH_SOURCE_ID, versions.map { it.copy(read = it.id == 3L) }))
    }

    private suspend fun downloaded(source: Long): List<Long> {
        val preferences = mockk<DownloadPreferences> {
            every { downloadNewChapters().get() } returns true
            every { downloadNewUnreadChaptersOnly().get() } returns false
            every { downloadNewChapterCategories().get() } returns emptySet()
            every { downloadNewChapterCategoriesExclude().get() } returns emptySet()
        }
        val categories = mockk<GetCategories> { coEvery { await(1L) } returns emptyList() }
        return FilterChaptersForDownload(mockk(), mockk(), preferences, categories)
            .await(Manga.create().copy(id = 1L, source = source, favorite = true), versions).map { it.id }
    }

    @Test
    fun `new versions are not downloaded by themselves, new chapters of other titles are`() = runTest {
        assertEquals(emptyList<Long>(), downloaded(EH_SOURCE_ID))
        assertEquals(emptyList<Long>(), downloaded(EXH_SOURCE_ID))
        assertEquals(listOf(3L, 2L, 1L), downloaded(5L))
    }
}
