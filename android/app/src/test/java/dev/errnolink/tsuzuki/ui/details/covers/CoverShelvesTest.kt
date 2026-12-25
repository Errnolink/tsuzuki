package dev.errnolink.tsuzuki.ui.details.covers

import dev.errnolink.tsuzuki.mangabaka.covers.BakaCover
import exh.md.handlers.MangaDexArtwork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverShelvesTest {
    private fun art(volume: String?, locale: String?) = MangaDexArtwork("$volume-$locale", "m", "$volume-$locale.jpg", volume, locale, "").asCover()
    private val covers = listOf(art("10", "ja"), art("2", "ja"), art(null, "ja"), art("1", "ja"), art("1", "en"), art("1", "fr"), art("1", "es-la"))

    @Test
    fun `the reader's language and the original stand first, the others wait behind the filter`() {
        val shown = CoverShelves.languages(covers, "en", "ja")
        assertEquals(listOf("en", "ja"), shown)
        assertEquals(listOf("es-la", "fr"), CoverShelves.others(covers, shown))
        assertEquals(listOf("es-la", "ja"), CoverShelves.languages(covers, "es", "ja"))
        assertEquals(listOf("ja"), CoverShelves.languages(covers, "ja", "ja"))
    }

    @Test
    fun `one language needs no filter, and neither language there means all are shown`() {
        assertEquals(emptyList<String>(), CoverShelves.others(covers.take(4), CoverShelves.languages(covers.take(4), "en", "ja")))
        val rest = listOf(art("1", "fr"), art("2", "fr"), art("1", "pl"))
        assertEquals(listOf("fr", "pl"), CoverShelves.languages(rest, "en", "ja"))
    }

    @Test
    fun `the cover a title has is always to be seen`() {
        assertEquals(listOf("en", "ja", "fr"), CoverShelves.languages(covers, "en", "ja", current = art("1", "fr")))
    }

    @Test
    fun `MangaDex's own language names are read right`() {
        assertEquals(listOf("es-419", "zh-Hant", "ja-Latn", "pt-br", "en"), listOf("es-la", "zh-hk", "ja-ro", "pt-br", "en").map(::languageTag))
    }

    @Test
    fun `volumes count as numbers, and what has none comes last`() {
        val shelf = CoverShelves.shelves(covers, listOf("ja")).single()
        assertEquals(listOf("1", "2", "10", null), shelf.covers.map { it.volume })
    }

    @Test
    fun `the current cover is the chosen one, else the one the title points to, whatever its size`() {
        val url = "https://uploads.mangadex.org/covers/m/"
        val real = listOf(MangaDexArtwork("a", "m", "a.jpg", "1", "en", "").asCover(), MangaDexArtwork("b", "m", "b.jpg", "2", "en", "").asCover())
        assertEquals("b", CoverShelves.current(real, "${url}b.jpg.512.jpg", custom = false, chosen = null)?.id)
        assertEquals("a", CoverShelves.current(real, "${url}b.jpg", custom = true, chosen = "${url}a.jpg")?.id)
        // A picture of the reader's own is none of them.
        assertNull(CoverShelves.current(real, "${url}b.jpg", custom = true, chosen = null))
        assertNull(CoverShelves.current(real, "https://elsewhere/1.jpg", custom = false, chosen = null))
    }

    @Test
    fun `there is more only when there is another cover`() {
        val own = art("1", "en")
        assertFalse(CoverState().hasMore)
        assertFalse(CoverState(news = CoverNews.Ready).hasMore)
        assertFalse(CoverState(news = CoverNews.Ready, covers = listOf(own), custom = true, chosen = own.url).hasMore)
        assertTrue(CoverState(news = CoverNews.Ready, covers = listOf(own)).hasMore)
        assertTrue(CoverState(news = CoverNews.Offline).hasMore)
    }

    @Test
    fun `a cover that isn't on MangaDex comes before all others`() {
        val state = CoverState(news = CoverNews.Ready, covers = covers, language = "en", original = "ja")
        assertEquals(listOf(CoverItem.Own, "1-en", "1-ja", "2-ja", "10-ja", "null-ja"), state.items(state.languages()).map { it.key })
    }

    private fun baka(id: Long, type: String, index: String?) = BakaCover(id, type, index, index?.toDoubleOrNull(), "en", url = "https://images.mangabaka.dev/$id").asCover()

    @Test
    fun `MangaBaka's volumes come first, then seasons, then the rest`() {
        val covers = listOf(baka(1, "other", null), baka(2, "season", "1"), baka(3, "volume", "10"), baka(4, "volume", "2"))
        assertEquals(listOf("Volume 2", "Volume 10", "Season 1", "Extra artwork"), CoverShelves.shelves(covers, listOf("en")).single().covers.map { it.label })
    }

    @Test
    fun `a series the reader chose can be chosen anew even without covers`() {
        val none = CoverState(news = CoverNews.Ready, baka = true, linked = true)
        assertFalse(none.hasMore)
        assertFalse(none.settable)
        assertTrue(none.copy(credit = CoverCredit("", byHand = true)).hasMore)
        assertFalse(none.copy(credit = CoverCredit("", byHand = false)).hasMore)
        assertTrue(none.copy(covers = listOf(baka(1, "volume", "1"))).settable)
    }
}
