package dev.errnolink.tsuzuki.mangabaka.covers

import android.app.Application
import dev.errnolink.tsuzuki.ui.details.covers.CoverShelves
import exh.source.EH_SOURCE_ID
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.manga.model.Manga

/** Which series a title is, and its covers, with the recorded answers of MangaBaka. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class BakaCoversTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val site = FakeBaka(FakeBaka::witch)
    private val title = Manga.create().copy(id = 7, ogTitle = "Witch Hat Atelier", source = 1)
    private var links = emptyList<String>()
    private var ratings = setOf("safe", "suggestive")
    private var now = System.currentTimeMillis()
    private lateinit var store: BakaStore
    private lateinit var covers: BakaCovers

    @Before
    fun open() {
        store = BakaStore(AndroidPreferenceStore(RuntimeEnvironment.getApplication()), folder.root)
        covers = BakaCovers(site.api, store, { links }, { ratings }, { now })
    }

    private fun find(manga: Manga = title) = runBlocking { covers.find(manga) }
    private fun paths() = site.asked.map { it.encodedPath.removePrefix("/v1/") }
    private fun candidates() = (find() as BakaFind.Ask).candidates
    private fun load(series: BakaSeries) = runBlocking { covers.covers(title, series) { CoverShelves.wanted(it, "en", series.original) }.toList() }

    @Test
    fun `a tracker link settles it without a question, once`() {
        links = listOf("anilist/98263")
        val found = find() as BakaFind.Known
        assertEquals(2409L, found.series.id)
        assertEquals("ja", found.series.original)
        assertFalse(found.byHand)
        find()
        assertEquals(listOf("source/anilist/98263"), paths())
    }

    @Test
    fun `MangaBaka's own number is looked up as it is`() {
        links = listOf("mangabaka/2409")
        assertEquals(2409L, (find() as BakaFind.Known).series.id)
        assertEquals(listOf("series/2409"), paths())
    }

    @Test
    fun `one that was merged into another is followed there`() {
        site.answers = { Answer(200, """{"data":{"series":[{"id":5,"state":"merged","merged_with":2409,"title":"Witch"},{"id":2409,"state":"active","merged_with":null,"title":"Witch"}]}}""") }
        links = listOf("kitsu/1")
        assertEquals(2409L, (find() as BakaFind.Known).series.id)
    }

    @Test
    fun `a link that stands for several is a question`() {
        site.answers = { Answer(200, """{"data":{"series":[{"id":5,"title":"One"},{"id":6,"title":"Two"}]}}""") }
        links = listOf("kitsu/1")
        assertEquals(listOf(5L, 6L), candidates().map { it.id })
        assertNull(store.answer(title.id))
    }

    @Test
    fun `without a link nothing is picked, not even the only one of that name`() {
        assertEquals(listOf("Witch Hat Atelier", "Witch Hat Atelier Kitchen", "Archives of Witch Hat Atelier", "The Art of Witch Hat Atelier (Artbook)"), candidates().map { it.title })
        site.answers = { Answer(200, """{"data":[{"id":5,"state":"active","title":"Witch Hat Atelier"}]}""") }
        assertEquals(1, candidates().size)
        assertNull(store.answer(title.id))
        val search = site.asked.last()
        assertEquals("Witch Hat Atelier", search.queryParameter("q"))
        assertEquals("novel", search.queryParameter("type_not"))
        assertEquals(listOf("safe", "suggestive"), search.queryParameterValues("content_rating"))
    }

    @Test
    fun `the reader's answer is kept, and can be taken back`() = runBlocking {
        val chosen = candidates().first()
        covers.confirm(title, chosen)
        site.asked.clear()
        assertEquals(BakaFind.Known(chosen, byHand = true), find())
        covers.confirm(title, null)
        assertEquals(BakaFind.Declined, find())
        assertEquals("nobody is asked twice", emptyList<String>(), paths())
        covers.forget(title)
        assertEquals(4, candidates().size)
    }

    @Test
    fun `a link that comes later counts more than the reader's answer, one that isn't known doesn't`() = runBlocking {
        val kitchen = candidates()[1]
        covers.confirm(title, kitchen)
        links = listOf("kitsu/404")
        assertEquals(kitchen.id, (find() as BakaFind.Known).series.id)
        site.asked.clear()
        find()
        assertEquals(emptyList<String>(), paths())
        links = listOf("anilist/98263", "kitsu/404")
        assertEquals(2409L, (find() as BakaFind.Known).series.id)
    }

    @Test
    fun `when the link goes, so does what it settled`() {
        links = listOf("anilist/98263")
        find()
        links = emptyList()
        assertTrue(find() is BakaFind.Ask)
    }

    @Test
    fun `without a network the reader's answer still holds`() = runBlocking {
        covers.confirm(title, candidates().first())
        links = listOf("anilist/98263")
        site.answers = { throw java.io.IOException("no network") }
        assertEquals(2409L, (find() as BakaFind.Known).series.id)
    }

    @Test
    fun `a gallery is not searched for`() {
        assertEquals(BakaFind.Nothing, find(title.copy(source = EH_SOURCE_ID)))
        assertEquals(emptyList<String>(), paths())
    }

    @Test
    fun `a long list comes in two parts, the reader's languages first, and is asked for once a day`() {
        links = listOf("anilist/98263")
        val series = (find() as BakaFind.Known).series
        site.asked.clear()
        val parts = load(series)
        assertEquals(listOf(48, 115), parts.map { it.size })
        assertEquals(setOf("en", "ja"), parts[0].map { it.language }.toSet())
        assertEquals("what was on view stays where it was", parts[0], parts[1].take(48))
        assertEquals("one to see how many, one for the first part, two for the rest", 4, site.asked.size)
        assertTrue(site.asked.all { it.queryParameterValues("type") == listOf("volume", "season", "other") && it.queryParameter("limit") == "50" })
        site.asked.clear()
        assertEquals(listOf(115), load(series).map { it.size })
        assertEquals(0, site.asked.size)
        now += 25 * 60 * 60 * 1000L
        assertEquals("the saved ones at once, then the new", listOf(115, 115), load(series).map { it.size })
    }

    @Test
    fun `a list that broke off is there without a network and finished later`() {
        links = listOf("anilist/98263")
        val series = (find() as BakaFind.Known).series
        site.answers = { if (it.queryParameterValues("language_not").isEmpty()) FakeBaka.witch(it) else throw java.io.IOException("broke off") }
        assertTrue(runCatching { load(series) }.isFailure)
        assertEquals(48, store.covers(series.id)!!.covers.size)
        site.answers = FakeBaka::witch
        assertEquals(listOf(48, 115), load(series).map { it.size }.distinct())
        assertTrue(store.covers(series.id)!!.complete)
    }

    @Test
    fun `pictures the reader doesn't want are left out, unless the series itself is like that`() {
        fun image(id: Int, rating: String) = """{"id":$id,"type":"volume","index":"$id","index_numeric":$id,"language":"en","content_rating":"$rating","image":{"url_template":null,"raw":{"url":"https://images.mangabaka.dev/$id"}}}"""
        site.answers = { Answer(200, """{"data":[${image(1, "safe")},${image(2, "erotica")},${image(3, "pornographic")}],"pagination":{"next":null}}""") }
        assertEquals(listOf(1L), load(BakaSeries(1, "One", rating = "safe")).last().map { it.id })
        assertEquals(listOf(1L, 2L), load(BakaSeries(2, "Two", rating = "erotica")).last().map { it.id })
    }

    @Test
    fun `when MangaBaka asks to wait, it is asked once more after that`() {
        var first = true
        site.answers = { if (first) Answer(429, ByteArray(0), retryAfter = 1).also { first = false } else FakeBaka.witch(it) }
        links = listOf("anilist/98263")
        val from = System.nanoTime()
        assertTrue(find() is BakaFind.Known)
        assertTrue(System.nanoTime() - from >= 1_000_000_000)
        site.answers = { Answer(429, ByteArray(0), retryAfter = 1) }
        links = listOf("kitsu/1")
        assertTrue("and not for ever", runCatching { find() }.isFailure)
        assertEquals(4, site.asked.size)
    }

    @Test
    fun `only widths MangaBaka makes are asked for`() {
        val template = "https://cdn.mangabaka.org/plain/w{width}/x.{format}"
        assertEquals(listOf("w120", "w480", "w560", "w960", "w960"), listOf(1, 480, 481, 960, 2000).map { BakaCover.sized(template, it)!!.split('/')[4] })
        assertEquals("https://images.mangabaka.dev/1", BakaCover(1, "volume", url = "https://images.mangabaka.dev/1").sized(480))
    }
}
