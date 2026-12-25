package dev.errnolink.tsuzuki.data.library

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get

class RemoveFromLibraryTest {
    init {
        runCatching { Injekt.get<GetCustomMangaInfo>() }.onFailure {
            Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        }
    }

    private val plain = mockk<HttpSource>()
    private val merged = mockk<MergedSource>()
    private val update = mockk<UpdateManga> { coEvery { awaitAll(any()) } returns true }
    private val covers = mockk<CoverCache> { every { deleteFromCache(any<Manga>(), any()) } returns 1 }
    private val downloads = mockk<DownloadManager>(relaxed = true)
    private val sources = mockk<SourceManager> {
        every { get(5L) } returns plain
        every { getOrStub(5L) } returns plain
        every { get(6L) } returns merged
        every { get(7L) } returns null
        every { getOrStub(7L) } returns mockk()
    }
    private val parts = listOf(title(21, 5), title(22, 5), title(23, 7))
    private val getMerged = mockk<GetMergedMangaById> { coEvery { await(20L) } returns parts }
    private val remove = RemoveFromLibrary(update, covers, sources, downloads, getMerged)

    private fun title(id: Long, source: Long) = Manga.create().copy(id = id, source = source, favorite = true)

    @Test
    fun `from the library only keeps the downloads`() = runTest {
        remove.await(listOf(title(1, 5)), fromLibrary = true, downloads = false)
        coVerify(exactly = 1) { update.awaitAll(listOf(MangaUpdate(id = 1, favorite = false))) }
        verify(exactly = 1) { covers.deleteFromCache(match<Manga> { it.id == 1L }, true) }
        confirmVerified(update, covers, downloads)
    }

    @Test
    fun `the downloads only leaves the title in the library`() = runTest {
        val title = title(1, 5)
        remove.await(listOf(title), fromLibrary = false, downloads = true)
        verify(exactly = 1) { downloads.deleteManga(title, plain, any()) }
        confirmVerified(update, covers, downloads)
    }

    @Test
    fun `a merged title loses the downloads of its parts, a missing source is left alone`() = runTest {
        remove.await(listOf(title(20, 6), title(30, 7)), fromLibrary = false, downloads = true)
        verify(exactly = 1) { downloads.deleteManga(parts[0], plain, any()) }
        verify(exactly = 1) { downloads.deleteManga(parts[1], plain, any()) }
        confirmVerified(update, downloads)
    }
}
