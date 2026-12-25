package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.online.all.EHentai
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EhWatchedTagsTest : EhSourceTest() {
    private val watchedOn = FilterList(EHentai.Watched(true))

    private fun myTags(watched: List<String>, hidden: List<String> = emptyList(), plain: List<String> = emptyList()): String {
        val rows = watched.map { it to "tagwatch_" } + hidden.map { it to "taghide_" } + plain.map { it to "" }
        return "<div id=\"usertags_outer\"><div id=\"usertag_0\"><input id=\"tagwatch_0\" type=\"checkbox\" checked></div>" +
            rows.withIndex().joinToString("") { (i, row) ->
                val n = i + 1
                fun box(kind: String) = "<input type=\"checkbox\" id=\"$kind$n\"${if (row.second == kind) " checked=\"checked\"" else ""}>"
                "<div id=\"usertag_$n\"><div><a><div id=\"tagpreview_$n\" class=\"gt\" title=\"${row.first}\">x</div></a></div>" +
                    box("tagwatch_") + box("taghide_") + "</div>"
            } + "</div>"
    }

    private fun list(vararg galleries: Pair<Int, String>, more: Boolean = false) =
        "<table class=\"itg\"><tbody>" + galleries.joinToString("") { (gid, tag) ->
            "<tr><td class=\"gl1e\"><img title=\"G$gid\" src=\"https://ehgt.org/$gid.jpg\"></td><td class=\"gl2e\"><div>" +
                "<div class=\"gl3e\"><div class=\"cn\">Manga</div><div>2026-01-01 10:00</div><div style=\"\"></div><div><a>me</a></div><div>20 pages</div></div>" +
                "<a href=\"https://exhentai.org/g/$gid/abc/\"><div><div></div><div><table><tr><td class=\"tc\">${tag.substringBefore(':')}:</td>" +
                "<td><div class=\"gt\">${tag.substringAfter(':')}</div></td></tr></table></div></div></a></div></td></tr>"
        } + "</tbody></table>" + if (more) "<div class=\"searchnav\"><div><a href=\"?next=1\">Next</a></div></div>" else ""

    private suspend fun search(page: Int = 1, query: String = "") = source.getSearchManga(page, query, watchedOn)
    private fun words(url: String) = url.toHttpUrl().queryParameter("f_search")!!

    @Test
    fun `the tag page tells watched from hidden`() {
        val tags = EhMyTags.parse(Jsoup.parse(myTags(listOf("female:big breasts", "artist:abc"), listOf("male:yaoi"), listOf("other:x"))))
        assertEquals(EhMyTags(listOf("female:big breasts", "artist:abc"), listOf("male:yaoi")), tags)
    }

    @Test
    fun `a search has eight terms at most and leaves hidden tags out`() {
        val tags = EhMyTags((1..20).map { "artist:a$it" }, (1..9).map { "female:h $it" })
        val search = EhWatchedSearch(tags, "")
        assertTrue(search.queries.all { q -> Regex("(?:[^\\s\"]|\"[^\"]*\")+").findAll(q).count() <= 8 })
        assertEquals(tags.watched, search.queries.flatMap { q -> Regex("~(artist:a\\d+)").findAll(q).map { it.groupValues[1] } })
        assertTrue(search.queries.all { "-female:\"h 1$\"" in it })
        assertFalse(search.shows(listOf("artist:a1", "female:h 9")))
        assertTrue(search.shows(listOf("artist:a1")))
    }

    @Test
    fun `the reader's own words take room, and too many leave none`() {
        val tags = EhMyTags((1..10).map { "artist:a$it" }, emptyList())
        assertEquals(2, EhWatchedSearch(tags, "one female:\"two words$\" three").queries.size)
        assertEquals(0, EhWatchedSearch(tags, "a b c d e f g h").queries.size)
        assertEquals(0, EhWatchedSearch(EhMyTags(emptyList(), listOf("a:b")), "").queries.size)
    }

    @Test
    fun `an empty watched list stays empty with one request unless it was asked for`() = check {
        answer { page("<p>No hits found</p>") }
        assertEquals(0, search().mangas.size)
        assertEquals(1, asked.size)
        assertTrue(asked[0], "/watched?" in asked[0])
    }

    @Test
    fun `a watched list with galleries is left alone`() = check {
        searchWatched.set(true)
        answer { page(list(5 to "artist:a1")) }
        assertEquals(listOf("G5"), search().mangas.map { it.title })
        assertEquals(1, asked.size)
    }

    @Test
    fun `groups take turns, one request per page, and each goes on where it was`() = check {
        searchWatched.set(true)
        answer { url ->
            when {
                "/watched" in url -> page("<p>No hits found</p>")
                "/mytags" in url -> page(myTags((1..10).map { "artist:a$it" }))
                "a1$" in words(url) && "next=" !in url -> page(list(100 to "artist:a1", 90 to "artist:a2", more = true))
                "a1$" in words(url) -> page(list(80 to "artist:a1"))
                else -> page(list(95 to "artist:a9"))
            }
        }
        val pages = mutableListOf(search() as MetadataMangasPage)
        while (pages.last().nextKey != null) pages += search(pages.last().nextKey!!.toInt()) as MetadataMangasPage
        assertEquals(listOf(listOf("G100", "G90"), listOf("G95"), listOf("G80")), pages.map { p -> p.mangas.map { it.title } })
        assertEquals(5, asked.size)
        assertTrue(asked.drop(2).none { "/watched" in it })
        assertEquals("90", asked.last().toHttpUrl().queryParameter("next"))
    }

    @Test
    fun `hidden galleries are left out, and three requests are the most for one page`() = check {
        searchWatched.set(true)
        answer { url ->
            when {
                "/watched" in url -> page("")
                "/mytags" in url -> page(myTags((1..40).map { "artist:a$it" }, listOf("male:no")))
                else -> page(list(7 to "male:no"))
            }
        }
        assertEquals(0, search().mangas.size)
        assertEquals(2 + 3, asked.size)
    }

    @Test
    fun `without watched tags nothing is searched`() = check {
        searchWatched.set(true)
        answer { page(if ("/mytags" in it) myTags(emptyList(), listOf("male:no")) else "") }
        assertEquals(0, search().mangas.size)
        assertEquals(2, asked.size)
    }
}
