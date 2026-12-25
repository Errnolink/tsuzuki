package dev.errnolink.tsuzuki.domain

import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga

class GetNextUnreadToDownloadTest {

    /** Ten chapters, newest first as a source lists them, of which the first two are read. */
    private val chapters = (10L downTo 1L).map { number ->
        Chapter.create().copy(
            id = number,
            mangaId = 1L,
            url = "/$number",
            name = "Chapter $number",
            chapterNumber = number.toDouble(),
            sourceOrder = 10 - number,
            read = number <= 2,
        )
    }

    private suspend fun next(
        amount: Int?,
        source: Long = 5L,
        chapters: List<Chapter> = this.chapters,
        present: Set<Long> = emptySet(),
    ): List<Long> {
        val ownChapters = mockk<GetChaptersByMangaId> { coEvery { await(1L, true) } returns chapters }
        val mergedChapters = mockk<GetMergedChaptersByMangaId> {
            coEvery { await(1L, any(), true) } returns chapters
        }
        val getManga = mockk<GetManga> { coEvery { await(1L) } returns Manga.create().copy(id = 1L, source = source) }
        val getNextChapters = GetNextChapters(ownChapters, mergedChapters, getManga, mockk())
        return GetNextUnreadToDownload(getNextChapters).await(1L, amount) { present }.map { it.id }
    }

    @Test
    fun `the next unread chapters come in reading order`() = runTest {
        assertEquals(listOf(3L, 4L, 5L), next(3))
    }

    @Test
    fun `chapters that are downloaded or queued don't use up a place`() = runTest {
        assertEquals(listOf(5L, 7L, 8L), next(3, present = setOf(3L, 4L, 6L)))
    }

    @Test
    fun `a merged title gets as many chapters as asked for too`() = runTest {
        assertEquals(listOf(5L, 7L, 8L), next(3, source = MERGED_SOURCE_ID, present = setOf(3L, 4L, 6L)))
    }

    @Test
    fun `a chapter its source took down is passed over`() = runTest {
        val takenDown = chapters.map {
            if (it.id == 4L) it.copy(memo = JsonObject(mapOf("nekoUnavailable" to JsonPrimitive(true)))) else it
        }
        assertEquals(listOf(3L, 5L, 6L), next(3, chapters = takenDown))
    }

    @Test
    fun `without an amount every unread chapter that is missing is picked, and fewer left than asked is fine`() = runTest {
        assertEquals((3L..10L).toList(), next(null))
        assertEquals(listOf(9L, 10L), next(5, present = (3L..8L).toSet()))
        assertEquals(emptyList<Long>(), next(5, present = (3L..10L).toSet()))
    }
}
