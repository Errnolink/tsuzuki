package dev.errnolink.tsuzuki.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class DownloadedChapterRetentionTest {

    private fun chapter(id: Long, number: Double) = Chapter.create().copy(
        id = id,
        mangaId = 1L,
        chapterNumber = number,
        name = "Ch. $number",
        url = "/ch/$id",
    )

    @Test
    fun `retains selected chapter when stale cache dropped it under downloadedOnly`() {
        val ch1 = chapter(101L, 1.0)
        val ch2 = chapter(202L, 2.0)
        val ch3 = chapter(303L, 3.0)

        val retained = retainSelectedDownloadedChapter(
            filtered = listOf(ch1, ch3),
            selectedChapter = ch2,
            comparator = compareBy { it.chapterNumber },
            isDownloadedOnDisk = { it.id == ch2.id },
        )
        assertEquals(listOf(ch1, ch2, ch3), retained)

        val notOnDisk = retainSelectedDownloadedChapter(
            filtered = listOf(ch1, ch3),
            selectedChapter = ch2,
            comparator = compareBy { it.chapterNumber },
            isDownloadedOnDisk = { false },
        )
        assertEquals(listOf(ch1, ch3), notOnDisk)
    }
}
