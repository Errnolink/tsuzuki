package dev.errnolink.tsuzuki.ehentai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import exh.favorites.FakeEhSite
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Path.Companion.toOkioPath
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** Counts what the previews of a gallery ask of the site. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EhPreviewsTest : EhSourceTest() {
    private var perPage = 20
    private var total = 65

    /** Part of the address of every sheet, so that a sheet can move. */
    private var place = "a"
    private val url = "/g/77/abc/?nw=always"
    private val cache get() = RuntimeEnvironment.getApplication().cacheDir

    @After
    fun tearDown() {
        listOf("eh_pages", "eh_previews", "eh_test_pictures").forEach { File(cache, it).deleteRecursively() }
    }

    private val listings get() = asked.filter { "/g/" in it }
    private val sheets get() = asked.filter { "ehgt.org" in it }

    /** The front page of a gallery, or one of its further pages, as the site shows both. */
    private fun gallery(url: String): String {
        val asked = Regex("[?&]p=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 0
        val first = minOf(asked, (total - 1) / perPage) * perPage + 1
        val last = minOf(first + perPage - 1, total)
        val thumbnails = (first..last).joinToString("") {
            val left = (it - first) * WIDTH
            "<a href=\"https://exhentai.org/s/hash$it/77-$it\"><div title=\"Page $it: $it.jpg\" style=\"width:${WIDTH}px;height:${HEIGHT}px;" +
                "background:transparent url(https://ehgt.org/w/$place/$first.webp) -${left}px 0 no-repeat\"></div></a>"
        }
        return "<h1 id=\"gn\">Quiet Harbour</h1><div id=\"gdd\"><table>" +
            "<tr><td class=\"gdt1\">Posted:</td><td class=\"gdt2\">2026-12-03 09:05</td></tr>" +
            "<tr><td class=\"gdt1\">Parent:</td><td class=\"gdt2\">None</td></tr></table></div>" +
            "<p class=\"gpc\">Showing $first - $last of $total images</p><div id=\"gdt\">$thumbnails</div>"
    }

    /** One stripe for each page, its shade telling the page's place on the sheet. */
    private fun sheet(): ByteArray {
        val bitmap = Bitmap.createBitmap(WIDTH * perPage, HEIGHT, Bitmap.Config.ARGB_8888)
        repeat(perPage) {
            Canvas(bitmap).drawRect(it * WIDTH.toFloat(), 0f, (it + 1) * WIDTH.toFloat(), HEIGHT.toFloat(), Paint().apply { color = Color.rgb(it * 10, 0, 0) })
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun FakeEhSite.Visit.picture(bytes: ByteArray?, code: Int = 200) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
        .body((bytes ?: ByteArray(0)).toResponseBody("image/png".toMediaType())).build()

    private fun open() = answer { url ->
        when {
            "/g/" in url && "exhentai.org" in url -> page(gallery(url))
            "ehgt.org/w/$place/" in url -> picture(sheet())
            else -> picture(null, 404)
        }
    }

    private val loader by lazy {
        ImageLoader.Builder(RuntimeEnvironment.getApplication())
            .components { add(EhThumbnailFetcher.Factory()); add(EhThumbnailKeyer()) }
            .memoryCache(null)
            .diskCache(DiskCache.Builder().directory(File(cache, "eh_test_pictures").toOkioPath()).build())
            .build()
    }

    private suspend fun picture(page: Int) =
        loader.execute(ImageRequest.Builder(RuntimeEnvironment.getApplication()).data(EhThumbnail(source, url, page)).build())

    private suspend fun stripe(page: Int) =
        ((picture(page) as? SuccessResult) ?: error("Page $page: ${(picture(page) as ErrorResult).throwable}")).image.toBitmap().run {
            assertEquals(WIDTH to HEIGHT, width to height)
            Color.red(getPixel(width / 2, height / 2)) / 10
        }

    @Test
    fun `related titles are one search for the name, not one for every word`() = check {
        answer { page("<html></html>") }
        val gallery = SManga.create().apply {
            this.url = this@EhPreviewsTest.url
            title = "(Spring Fair 9) [Lantern Works (Aki Morrow)] Quiet Harbour in the Rain [English] {Night Shift}"
        }
        source.getRelatedMangaList(gallery, {}) { _, _ -> }
        assertEquals("the gallery's own page and one search, before: 16, now $asked", 2, asked.size)
        val search = asked.single { "f_search" in it }
        assertTrue(search, "f_search=Quiet%20Harbour%20in%20the%20Rain&" in search)
    }

    @Test
    fun `a gallery whose details just came needs no request for its previews, nor the reader for its pages`() = check {
        open()
        runCatching { source.getMangaDetails(SManga.create().apply { this.url = "/g/77/abc/?nw=always"; title = "Quiet Harbour" }) }
        assertEquals(1, asked.size)

        assertEquals(65, source.pageCount(url))
        assertEquals(20 * WIDTH, source.thumbnail(url, 1).width * 20)
        assertEquals(1, asked.size)

        val pages = source.getPageList(SChapter.create().apply { this.url = this@EhPreviewsTest.url })
        assertEquals(65, pages.size)
        assertEquals("before: 2, the details and the page list", 1, asked.size)
    }

    @Test
    fun `a gallery from the library asks once, and the reader no more`() = check {
        open()
        assertEquals(65, source.pageCount(url))
        repeat(20) { source.thumbnail(url, it + 1) }
        assertEquals(65, source.getPageList(SChapter.create().apply { this.url = this@EhPreviewsTest.url }).size)
        assertEquals(1, asked.size)
    }

    @Test
    fun `further thumbnails ask once for each page of the site, and reading there asks for none`() = check {
        open()
        val all = coroutineScope { (1..65).map { async { source.thumbnail(url, it) } }.awaitAll() }
        assertEquals(65, all.distinct().size)
        assertEquals(4, asked.size)
        val pages = source.getPageList(SChapter.create().apply { this.url = this@EhPreviewsTest.url })
        assertEquals(4, asked.size)
        runCatching { source.getImageUrl(pages[50]) }
        assertEquals("no more than the page of the image itself", listOf("https://exhentai.org/s/hash51/77-51"), asked.drop(4).take(1))
        assertEquals(4, listings.size)
    }

    @Test
    fun `after a restart everything seen is still known`() = check {
        open()
        val before = source.thumbnail(url, 30)
        source = newSource()
        assertEquals(before, source.thumbnail(url, 30))
        assertEquals(65, source.pageCount(url))
        assertEquals("the first page, for the number of thumbnails on each, and the second", 2, asked.size)
    }

    @Test
    fun `an account that shows another number of thumbnails is noticed`() = check {
        open()
        source.pageCount(url)
        perPage = 10
        assertTrue(source.thumbnail(url, 55).sheet.endsWith("/51.webp"))
        assertTrue(asked.size <= 3)
    }

    @Test
    fun `the pictures of a sheet cost one request together`() = runBlocking {
        open()
        val stripes = (1..20).map { async { stripe(it) } }.awaitAll()
        assertEquals((0..19).toList(), stripes)
        assertEquals(1, listings.size)
        assertEquals(1, sheets.size)
        assertEquals(4, stripe(25))
        assertEquals(2, listings.size)
        assertEquals(2, sheets.size)
    }

    @Test
    fun `a sheet that moved is looked up once, and one that is gone is not asked for again and again`() = runBlocking {
        open()
        source.thumbnail(url, 1)
        place = "b"
        assertEquals(0, stripe(1))
        assertEquals(listOf(2, 2), listOf(listings.size, sheets.size))

        val before = asked.size
        answer { url -> if ("/g/" in url) page(gallery(url)) else picture(null, 404) }
        place = "c"
        assertTrue(picture(45) is ErrorResult)
        assertTrue("asked ${asked.drop(before)}", asked.size - before <= 4)
    }

    @Test
    fun `every way the site shows thumbnails is read`() {
        fun read(html: String) = EhPreviews.read(Jsoup.parse(html, "https://exhentai.org/g/77/abc/"))
        val link = "href=\"https://exhentai.org/s/hash/77-3\""
        val sheet = EhPreviews.Thumbnail("https://ehgt.org/w/1.webp", 200, 200, 283)
        assertEquals(
            "now", mapOf(3 to sheet),
            read("<div id=gdt><a $link><div title='Page 3: 3.jpg' style='width:200px;height:283px;background:transparent url(https://ehgt.org/w/1.webp) -200px 0 no-repeat'></div></a></div>"),
        )
        assertEquals(
            "with names under the pictures", mapOf(3 to sheet),
            read("<div id=gdt><a $link><div><div title='Page 3: 3.jpg' style='width:200px;height:283px;background:transparent url(https://ehgt.org/w/1.webp) -200px 0 no-repeat'></div><div>Page 3</div></div></a></div>"),
        )
        assertEquals(
            "before", mapOf(3 to EhPreviews.Thumbnail("https://ehgt.org/m/1.jpg", 200, 100, 142)),
            read("<div id=gdt><div class=gdtm><div style='margin:1px auto 0; width:100px; height:142px; background:transparent url(https://ehgt.org/m/1.jpg) -200px 0 no-repeat'><a $link><img alt='3' src='https://ehgt.org/g/blank.gif' style='width:100px; height:141px'></a></div></div></div>"),
        )
        assertEquals(
            "large ones", mapOf(3 to EhPreviews.Thumbnail("https://ehgt.org/aa/3.jpg")),
            read("<div id=gdt><div class=gdtl><a $link><img alt='3' src='https://ehgt.org/aa/3.jpg'></a></div></div>"),
        )
        assertEquals(emptyMap<Int, EhPreviews.Thumbnail>(), read("<div id=gdt><p>nothing</p></div>"))
        assertNull(EhPageList.shown(Jsoup.parse("<p>nothing</p>")))
    }

    private companion object {
        const val WIDTH = 40
        const val HEIGHT = 58
    }
}
