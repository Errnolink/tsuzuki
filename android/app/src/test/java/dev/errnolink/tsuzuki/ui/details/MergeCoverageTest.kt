package dev.errnolink.tsuzuki.ui.details

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class MergeCoverageTest {
    private fun release(owner: Long, number: Double, unavailable: Boolean = false) = Chapter.create().copy(
        mangaId = owner, chapterNumber = number,
        name = if (unavailable) "Chapter $number · Unavailable" else "Chapter $number",
    )

    @Test
    fun `two translations within one source are not another source and placeholders cannot claim coverage`() {
        val coverage = MergeCoverage.from(
            listOf(
                release(1, 1.0), release(1, 1.0), release(1, 2.0, true), release(1, 2.5),
                release(1, 3.0, true), release(1, -1.0), release(1, 7.0),
                release(2, 2.0), release(2, 2.5), release(2, 2.5), release(2, 3.0, true),
            ),
        )
        assertEquals(setOf(1.0, 2.0, 2.5, 7.0), coverage.available)
        assertEquals(setOf(3.0), coverage.missing)
        assertEquals(setOf(2.0), coverage.exclusive(2))
        assertEquals(setOf(1.0, 7.0), coverage.exclusive(1))
        assertEquals("2–2.5", coverage.numbers(2).chapterSpan())
    }

    @Test
    fun `compare excludes unavailable chapters and recognizes chapter numbers before importing`() {
        fun chapter(name: String, number: Float = -1f) = SChapter.create().apply {
            this.name = name
            chapter_number = number
        }
        val numbers = readableNumbers(
            "Archive",
            listOf(
                chapter("Archive Chapter 4"), chapter("Release", 4f), chapter("Archive Chapter 4.5"),
                chapter("Chapter 6 · Unavailable", 6f),
                chapter("Chapter 7", 7f).apply { memo = JsonObject(mapOf("nekoUnavailable" to JsonPrimitive(true))) },
                chapter("Cover"), chapter("No number", -2f),
            ),
        )
        assertEquals(setOf(4.0, 4.5), numbers)
    }

    @Test
    fun `actual release changes never imply an absent chapter or round a special`() {
        assertEquals("1–3, 3.5, 5", setOf(2.0, 3.5, 1.0, 5.0, 3.0).releaseList())
        assertEquals("1, 3, 5, +2", setOf(1.0, 3.0, 5.0, 7.0, 9.0).releaseList())
        assertEquals("0", setOf(0.0).chapterSpan())
        assertEquals("", emptySet<Double>().releaseList())
    }
}
