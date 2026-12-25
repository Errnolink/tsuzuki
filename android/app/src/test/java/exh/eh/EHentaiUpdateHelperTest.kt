package exh.eh

import android.content.Context
import eu.kanade.domain.manga.interactor.UpdateManga
import exh.source.EXH_SOURCE_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChapterByUrl
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.InsertFavoriteEntryAlternative
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

class EHentaiUpdateHelperTest {
    private val previous = Injekt
    private val getChapterByUrl = mockk<GetChapterByUrl>()
    private val getChapters = mockk<GetChaptersByMangaId>()
    private val getManga = mockk<GetManga>()
    private val getHistory = mockk<GetHistory>()
    private val upsertHistory = mockk<UpsertHistory>(relaxed = true)
    private val removeHistory = mockk<RemoveHistory>(relaxed = true)

    @TempDir
    lateinit var folder: File

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        Injekt.addSingleton(getChapterByUrl)
        Injekt.addSingleton(getChapters)
        Injekt.addSingleton(getManga)
        Injekt.addSingleton(getHistory)
        Injekt.addSingleton(upsertHistory)
        Injekt.addSingleton(removeHistory)
        Injekt.addSingleton(mockk<UpdateManga>(relaxed = true))
        Injekt.addSingleton(mockk<SetMangaCategories>(relaxed = true))
        Injekt.addSingleton(mockk<GetCategories> { coEvery { await(any<Long>()) } returns emptyList() })
        Injekt.addSingleton(mockk<ChapterRepository>(relaxed = true))
        Injekt.addSingleton(mockk<InsertFavoriteEntryAlternative>(relaxed = true))
    }

    @AfterEach
    fun tearDown() {
        Injekt = previous
    }

    @Test
    fun `chapters are looked up together, and history is left alone when nothing merges`() = runBlocking {
        val chapters = (1L..8L).map { chapter(it, mangaId = 1) }
        val waiting = AtomicInteger()
        val allStarted = CompletableDeferred<Unit>()
        coEvery { getChapterByUrl.await(any()) } coAnswers {
            if (waiting.incrementAndGet() == chapters.size) allStarted.complete(Unit)
            withTimeout(5_000) { allStarted.await() }
            chapters.filter { it.url == firstArg<String>() }
        }
        coEvery { getManga.await(1L) } returns gallery(1)
        coEvery { getChapters.await(1, any()) } returns chapters
        coEvery { getHistory.await(any<Long>()) } returns emptyList()

        val (accepted, discarded, new) = helper().findAcceptedRootAndDiscardOthers(EXH_SOURCE_ID, chapters)

        assertEquals(1L, accepted.manga.id)
        assertEquals(chapters, accepted.chapters)
        assertEquals(0, discarded.size + new.size)
        coVerify(exactly = 0) { getHistory.await(any<Long>()) }
    }

    @Test
    fun `merging still moves the read history to the gallery that stays`() = runBlocking {
        val kept = chapter(1, mangaId = 1, version = 1)
        val copy = chapter(2, mangaId = 2, version = 1)
        coEvery { getChapterByUrl.await(copy.url) } returns listOf(copy, kept)
        coEvery { getManga.await(1L) } returns gallery(1)
        coEvery { getManga.await(2L) } returns gallery(2)
        coEvery { getChapters.await(1, any()) } returns listOf(kept)
        coEvery { getChapters.await(2, any()) } returns listOf(copy)
        val readAt = Date(1_000)
        coEvery { getHistory.await(1L) } returns emptyList()
        coEvery { getHistory.await(2L) } returns listOf(History(id = 9, chapterId = 2, readAt = readAt, readDuration = 30))

        val (accepted, discarded) = helper().findAcceptedRootAndDiscardOthers(EXH_SOURCE_ID, listOf(copy))

        assertEquals(1L, accepted.manga.id)
        assertEquals(listOf(2L), discarded.map { it.manga.id })
        coVerify(exactly = 1) { upsertHistory.await(HistoryUpdate(1, readAt, 30)) }
        coVerify(exactly = 1) { removeHistory.await(listOf(9L)) }
    }

    private fun helper() = EHentaiUpdateHelper(mockk<Context> { every { filesDir } returns folder })

    private fun gallery(id: Long) = Manga.create().copy(id = id, source = EXH_SOURCE_ID, url = "/g/$id/a/", favorite = true)

    private fun chapter(id: Long, mangaId: Long, version: Long = id) =
        Chapter.create().copy(id = id, mangaId = mangaId, url = "/g/$version/a/", name = "v1: a")
}
