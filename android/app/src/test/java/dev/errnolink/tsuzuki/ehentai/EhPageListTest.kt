package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.io.File

class EhPageListTest : EhSourceTest() {
    private var perPage = 20
    private val chapter = SChapter.create().apply { url = "/g/77/abc/?nw=always" }

    @After
    fun tearDown() {
        File(RuntimeEnvironment.getApplication().cacheDir, "eh_pages").deleteRecursively()
    }

    private fun thumbnails(url: String, total: Int, says: Boolean = true): String {
        val asked = (Regex("[?&]p=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 0)
        // Past the end the site shows the last page
        val first = minOf(asked, (total - 1) / perPage) * perPage + 1
        val last = minOf(first + perPage - 1, total)
        val next = if (last < total) "<a onclick=\"return false\" href=\"https://exhentai.org/g/77/abc/?p=${last / perPage}\">></a>" else ""
        return (if (says) "<p class=\"gpc\">Showing $first - $last of ${"%,d".format(total)} images</p>" else "") +
            "<div id=\"gdt\">" + (first..last).joinToString("") {
                "<a href=\"${viewer(it)}\"><div title=\"Page $it: $it.jpg\"></div></a>"
            } + "</div>$next"
    }

    private fun viewer(n: Int) = "https://exhentai.org/s/hash$n/77-$n"

    private fun gallery(total: Int, says: Boolean = true) = answer { url ->
        if ("/g/" in url) {
            page(thumbnails(url, total, says))
        } else {
            page("<img id=\"img\" src=\"https://h1.hath.network/${url.substringAfterLast('/')}.jpg\">")
        }
    }

    private suspend fun pages() = source.getPageList(chapter)
    private val thumbnailRequests get() = asked.count { "/g/" in it }

    @Test
    fun `a gallery of twenty-four pages needs one request`() = check {
        gallery(24)
        assertEquals(24, pages().size)
        assertEquals(1, asked.size)
    }

    @Test
    fun `a gallery of five thousand pages opens with one request`() = check {
        gallery(5000)
        val pages = pages()
        assertEquals(5000, pages.size)
        assertEquals((0 until 5000).toList(), pages.map { it.index })
        assertEquals(1, asked.size)
    }

    @Test
    fun `every page finds its own image, and no thumbnail page is fetched twice`() = check {
        gallery(65)
        val pages = pages()
        val images = coroutineScope { pages.map { async { source.getImageUrl(it) } }.awaitAll() }
        assertEquals((1..65).map { "https://h1.hath.network/77-$it.jpg" }, images)
        assertEquals((1..65).map(::viewer), pages.map { it.url })
        // As many as walking them took
        assertEquals(4, thumbnailRequests)
    }

    @Test
    fun `a chapter opened again after a restart asks for nothing it knew`() = check {
        gallery(65)
        val pages = pages()
        source.getImageUrl(pages[25])
        assertEquals(2, thumbnailRequests)

        val saved = pages.map { Page(it.index, it.url) }
        source = newSource()
        source.getImageUrl(saved[30])
        assertEquals(viewer(31), saved[30].url)
        assertEquals(2, thumbnailRequests)
    }

    @Test
    fun `another number of thumbnails per page is noticed`() = check {
        gallery(200)
        val pages = pages()
        perPage = 40
        source.getImageUrl(pages[110])
        assertEquals(viewer(111), pages[110].url)
        assertEquals(4, thumbnailRequests)
        perPage = 10
        source.getImageUrl(pages[190])
        assertEquals(viewer(191), pages[190].url)
    }

    @Test
    fun `a page that is gone fails without a loop`() = check {
        gallery(65)
        val pages = pages()
        gallery(30)
        assertTrue(runCatching { source.getImageUrl(pages[60]) }.isFailure)
        assertTrue(thumbnailRequests <= 4)
    }

    @Test
    fun `without the line that tells the length the thumbnails are walked`() = check {
        gallery(65, says = false)
        assertEquals((1..65).map(::viewer), pages().map { it.url })
        assertEquals(4, asked.size)
    }
}
