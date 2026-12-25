package dev.errnolink.tsuzuki.mangadex.covers

import exh.md.handlers.MangaDexArtwork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverChoiceTest {
    private fun art(volume: String?, locale: String?) = MangaDexArtwork("$volume-$locale", "m", "$volume-$locale.jpg", volume, locale, "")
    private fun List<MangaDexArtwork>.pick(volume: String?, vararg languages: String?) = CoverChoice.cover(this, volume, languages.toList())?.id
    private val list = listOf(ChapterVolume(1.0, "1"), ChapterVolume(5.0, "2"), ChapterVolume(6.0, null), ChapterVolume(9.0, "3"))

    @Test
    fun `a chapter takes its own volume, else that of the nearest chapter before it`() {
        assertEquals("7", CoverChoice.volume("7", 5.0, list))
        assertEquals("2", CoverChoice.volume(null, 6.0, list))
        assertEquals("2", CoverChoice.volume("", 8.5, list))
        assertEquals("3", CoverChoice.volume(null, 400.0, list))
        assertNull(CoverChoice.volume(null, 0.5, list))
        assertNull(CoverChoice.volume(null, null, list))
    }

    @Test
    fun `the same chapter by another group knows the volume too`() {
        assertEquals("2", CoverChoice.volume(null, 6.0, list + ChapterVolume(6.0, "2") + ChapterVolume(5.5, "1")))
    }

    @Test
    fun `a volume can be read from a chapter's name`() {
        assertEquals("12", CoverChoice.volumeInName("Vol.12 Ch.98 - The End"))
        assertEquals("2.5", CoverChoice.volumeInName("Volume 2.5"))
        assertNull(CoverChoice.volumeInName("Ch.98 - Vol.12"))
        assertNull(CoverChoice.volumeInName("Volcano"))
    }

    @Test
    fun `a volume without a cover keeps the last one that has one`() {
        val covers = listOf(art("1", "ja"), art("2", "ja"), art("4", "ja"))
        assertEquals("2-ja", covers.pick("3", "en", "ja"))
        assertEquals("4-ja", covers.pick("9", "en", "ja"))
        assertNull(covers.pick("0", "en", "ja"))
        assertNull(covers.pick(null, "en", "ja"))
        assertNull(emptyList<MangaDexArtwork>().pick("1", "en"))
    }

    @Test
    fun `the reader's language comes first, then the original, then any`() {
        val covers = listOf(art("2", "fr"), art("2", "ja"), art("2", "en"))
        assertEquals("2-en", covers.pick("2", "en", "ja"))
        assertEquals("2-ja", covers.dropLast(1).pick("2", "en", "ja"))
        assertEquals("2-fr", covers.take(1).pick("2.0", "en", "ja"))
        // The right volume counts for more than the language.
        assertEquals("2-fr", (covers.take(1) + art("1", "en")).pick("2", "en", "ja"))
        assertEquals("2-pt-br", listOf(art("2", "pt"), art("2", "pt-br")).pick("2", "pt-br"))
        assertEquals("2-pt", listOf(art("2", "ja"), art("2", "pt")).pick("2", "pt-br", "ja"))
    }

    @Test
    fun `extra artwork and named volumes`() {
        assertNull(listOf(art(null, "en")).pick("1", "en"))
        assertEquals("Extra-en", listOf(art("1", "en"), art("Extra", "en")).pick("extra", "en"))
    }

    @Test
    fun `an old chapter counts only once the reader goes on from there`() {
        val numbers = listOf(1.0, 2.0, 3.0, 4.0, 5.0)
        var trail = CoverTrail(number = 5.0, goingOn = true)
        fun read(number: Double, laterRead: Boolean): Boolean {
            val on = CoverChoice.goesOn(trail, number, numbers, laterRead)
            trail = trail.copy(number = number, goingOn = on)
            return on
        }
        assertFalse(read(2.0, laterRead = true))
        assertFalse(read(2.0, laterRead = true))
        assertTrue(read(3.0, laterRead = true))
        assertTrue(read(3.0, laterRead = true))
        assertFalse(read(1.0, laterRead = true))
        assertFalse(read(4.0, laterRead = true))
        // Nothing after it is read, so this is where the reader is.
        assertTrue(read(1.0, laterRead = false))
    }
}
