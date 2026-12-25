package dev.errnolink.tsuzuki.ehentai

import android.net.ConnectivityManager
import eu.kanade.tachiyomi.source.model.Page
import exh.favorites.FakeEhSite
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class EhImagesTest : EhSourceTest() {
    private fun viewer(n: Int, original: Boolean = false) =
        "<div id=\"i3\"><img id=\"img\" src=\"https://h$n.hath.network/h/a.jpg\"></div>" +
            "<a id=\"loadfail\" onclick=\"return nl('key-$n')\">reload</a>" +
            if (original) "<div id=\"i6\"><a href=\"https://exhentai.org/fullimg/1/1/k$n/a.jpg\">Download original</a></div>" else ""

    private fun page() = Page(0, VIEWER)

    /** What the downloader and the reader do: the address first, then the image. */
    private suspend fun load(page: Page): Result<String> = runCatching {
        if (page.imageUrl == null) page.imageUrl = source.getImageUrl(page)
        source.getImage(page).use { it.body.string() }
    }

    private fun isImage(url: String) = "hath.network" in url

    @Test
    fun `a good image takes one page and one image request`() = check {
        answer { if (isImage(it)) page(PICTURE, type = "image/jpeg") else page(viewer(1)) }
        assertEquals(PICTURE, load(page()).getOrThrow())
        assertEquals(2, asked.size)
        assertEquals(0, currentTime)
    }

    @Test
    fun `a failed image is asked for at a fresh address each time`() = check {
        var pages = 0
        answer { url ->
            when {
                !isImage(url) -> page(viewer(++pages))
                "h3" in url -> page(PICTURE, type = "image/jpeg")
                else -> page("", 404, type = "image/jpeg")
            }
        }
        assertEquals(PICTURE, load(page()).getOrThrow())
        assertEquals(listOf("h1", "h2", "h3"), asked.filter(::isImage).map { it.substring(8, 10) })
        assertEquals(listOf(VIEWER, "$VIEWER?nl=key-1", "$VIEWER?nl=key-1&nl=key-2"), asked.filterNot(::isImage))
        assertEquals(1500, currentTime)
    }

    @Test
    fun `an image that never comes takes four tries, also when the downloader comes back`() = check {
        answer { if (isImage(it)) throw IOException("reset") else page(viewer(1)) }
        val error = load(page()).exceptionOrNull()!!
        assertEquals(EhStop.FAILED, error.ehStop())
        assertTrue(error is EhStoppedException)
        assertEquals("reset", error.message)
        assertEquals(4, asked.count(::isImage))
        assertEquals(4, asked.count { !isImage(it) })
    }

    @Test
    fun `tries are counted over the whole page, not per call`() = check {
        var images = 0
        // The first answer looks fine, but its body breaks later, so the downloader calls again
        answer { if (!isImage(it)) page(viewer(1)) else if (++images == 3) page("GIF8", type = "image/jpeg") else page("", 502) }
        val page = page()
        load(page).getOrThrow()
        assertTrue(load(page).isFailure)
        // 502, 502, half, 502
        assertEquals(4, images)
    }

    @Test
    fun `the reader's own retry starts anew`() = check {
        answer { if (isImage(it)) page("", 502) else page(viewer(1)) }
        val page = page()
        load(page)
        load(page)
        assertEquals(8, asked.count(::isImage))
    }

    @Test
    fun `images that keep breaking off take four requests`() = check {
        answer { if (isImage(it)) page("GIF8", type = "image/jpeg") else page(viewer(1)) }
        val page = page()
        assertEquals(listOf(true, true, true, true, false), List(5) { load(page).isSuccess })
        assertEquals(4, asked.count(::isImage))
    }

    @Test
    fun `the image limit stops every page at once`() = check {
        answer { page("<img id=\"img\" src=\"https://ehgt.org/g/509.gif\">") }
        assertEquals(EhStop.IMAGE_LIMIT, load(page()).exceptionOrNull()!!.ehStop())
        repeat(20) { assertEquals(EhStop.IMAGE_LIMIT, load(Page(it, VIEWER)).exceptionOrNull()!!.ehStop()) }
        assertEquals(1, asked.size)
        assertEquals(10, EhTraffic.shared.minutesLeft(EhStop.IMAGE_LIMIT))
    }

    @Test
    fun `the image limit in words from the image server stops too`() = check {
        answer { if (isImage(it)) page("You have exceeded your image viewing limits.") else page(viewer(1)) }
        assertEquals(EhStop.IMAGE_LIMIT, load(page()).exceptionOrNull()!!.ehStop())
        assertEquals(2, asked.size)
    }

    @Test
    fun `a page of words is not kept as an image`() = check {
        answer { if (isImage(it)) page("<p>Something else</p>") else page(viewer(1)) }
        val error = load(page()).exceptionOrNull()!!
        assertEquals(EhStop.REFUSED, error.ehStop())
        assertTrue(error.message, error.message!!.endsWith("Something else"))
        assertEquals(2, asked.size)
    }

    @Test
    fun `an unknown warning is not kept as an image, whatever it calls itself`() {
        for (type in listOf("text/html", "text/plain", "image/jpeg", "image/gif", "application/octet-stream")) check {
            source = newSource()
            answer { if (isImage(it)) page("<h1>Notice</h1>Your account is watched", type = type) else page(viewer(1)) }
            val result = load(page())
            assertEquals(type, EhStop.REFUSED, result.exceptionOrNull()?.ehStop())
            assertTrue(result.exceptionOrNull()!!.message!!.endsWith("Notice Your account is watched"))
        }
    }

    @Test
    fun `a second warning in a row stops the gallery, and only that one`() = check {
        answer { if (isImage(it)) page("Slow down, please.", type = "image/jpeg") else page(viewer(1)) }
        repeat(20) { assertEquals(EhStop.REFUSED, load(Page(it, "https://exhentai.org/s/a$it/1-${it + 1}")).exceptionOrNull()?.ehStop()) }
        assertEquals("two pages of two requests", 4, asked.size)
        // Its thumbnail pages are requests too
        assertTrue(runCatching { source.getPageList(chapter("/g/1/token/")) }.isFailure)
        assertEquals(4, asked.size)

        answer { if (isImage(it)) page(PICTURE, type = "image/jpeg") else page(viewer(1)) }
        assertEquals(PICTURE, load(Page(0, "https://exhentai.org/s/b/2-1")).getOrThrow())
    }

    @Test
    fun `a page without an image counts as a warning too`() = check {
        answer { page("Slow down, please.") }
        repeat(5) { assertTrue(load(Page(it, "https://exhentai.org/s/a$it/1-${it + 1}")).isFailure) }
        assertEquals(2, asked.size)
    }

    @Test
    fun `an image in between keeps the gallery open`() = check {
        var images = 0
        answer { if (!isImage(it)) page(viewer(1)) else if (++images % 2 == 0) page(PICTURE, type = "image/jpeg") else page("Hm", type = "image/jpeg") }
        val results = List(6) { load(Page(it, "https://exhentai.org/s/a$it/1-${it + 1}")).isSuccess }
        assertEquals(listOf(false, true, false, true, false, true), results)
    }

    @Test
    fun `a stopped gallery is asked again after ten minutes`() = check {
        var clock = 0L
        val images = EhImages(EhTraffic({ clock }), { null }, { "$it" }, { clock })
        repeat(2) { assertTrue(runCatching { images.refused("https://exhentai.org/s/a/1-1", "no") }.isFailure) }
        assertEquals("10", runCatching { images.check("https://exhentai.org/g/1/t/?p=3#page=80") }.exceptionOrNull()?.message)
        clock = 10 * 60_000L
        images.check("https://exhentai.org/s/b/1-2")
    }

    @Test
    fun `every format of the reader is an image, under any name`() {
        fun bytes(vararg start: Int) = ByteArray(40).also { all -> start.forEachIndexed { i, it -> all[i] = it.toByte() } }
        fun words(at: Int, text: String, all: ByteArray = ByteArray(40)) = all.also { text.toByteArray().copyInto(it, at) }
        val formats = mapOf(
            "jpeg" to bytes(0xFF, 0xD8, 0xFF, 0xE0),
            "png" to bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            "gif" to words(0, "GIF89a"),
            "webp" to words(8, "WEBPVP8 ", words(0, "RIFF")),
            "avif" to words(4, "ftypavif"),
            "heif" to words(4, "ftypheic"),
            "jxl" to bytes(0xFF, 0x0A),
            "jxl in its box" to words(4, "JXL ", bytes(0, 0, 0, 0x0C)),
        )
        formats.forEach { (name, start) -> assertTrue(name, EhImageStart.isImage(start)) }
        listOf("<html>", "Your account", "", "{\"error\":1}", "\n\n<!DOCTYPE html>").forEach {
            assertFalse(it, EhImageStart.isImage(it.toByteArray()))
        }
    }

    @Test
    fun `an answer without a single byte is tried again like a broken one`() = check {
        var images = 0
        answer { if (!isImage(it)) page(viewer(1)) else page(if (++images < 3) "" else PICTURE, type = "image/jpeg") }
        assertEquals(PICTURE, load(page()).getOrThrow())
        assertEquals(3, images)
    }

    @Test
    fun `the image limit is known in place of any page of the site`() = check {
        answer { page("You have exceeded your image viewing limits. Note that you can reset them by going to your home page") }
        assertEquals(EhStop.IMAGE_LIMIT, runCatching { source.getLatestUpdates(1) }.exceptionOrNull()?.ehStop())
    }

    private fun chapter(url: String) = eu.kanade.tachiyomi.source.model.SChapter.create().also { it.url = url; it.name = "" }

    @Test
    fun `a ban stays behind on the network it was met on`() = check {
        answer { page(FakeEhSite.BANNED) }
        moveTo(ConnectivityManager.TYPE_WIFI)
        runCatching { source.getLatestUpdates(1) }
        moveTo(null)
        runCatching { source.getLatestUpdates(1) }
        assertEquals("on the same network, and without one", 1, asked.size)

        moveTo(ConnectivityManager.TYPE_MOBILE)
        answer { page(viewer(1)) }
        runCatching { source.getLatestUpdates(1) }
        assertEquals("on another network", 2, asked.size)

        moveTo(ConnectivityManager.TYPE_WIFI)
        assertEquals(EhStop.BANNED, runCatching { source.getLatestUpdates(1) }.exceptionOrNull()!!.ehStop())
        assertEquals("back on the banned one", 2, asked.size)
    }

    @Test
    fun `a ban on the second network closes that one too`() = check {
        answer { page(FakeEhSite.BANNED) }
        moveTo(ConnectivityManager.TYPE_WIFI)
        runCatching { source.getLatestUpdates(1) }
        moveTo(ConnectivityManager.TYPE_MOBILE)
        repeat(3) { runCatching { source.getLatestUpdates(1) } }
        assertEquals(2, asked.size)
    }

    @Test
    fun `a ban answered after the change belongs to the old network`() = check {
        moveTo(ConnectivityManager.TYPE_WIFI)
        answer {
            moveTo(ConnectivityManager.TYPE_MOBILE)
            page(FakeEhSite.BANNED)
        }
        repeat(2) { runCatching { source.getLatestUpdates(1) } }
        assertEquals(2, asked.size)
    }

    private val phone by lazy { RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java) }

    /** Robolectric forgets all networks when none is active. */
    @Suppress("DEPRECATION")
    private val networks by lazy {
        listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE).associateWith(phone::getNetworkInfo)
    }

    private fun moveTo(type: Int?) = shadowOf(phone).setActiveNetworkInfo(networks[type])

    @Test
    fun `after a ban nothing goes out, whatever is asked`() = check {
        answer { page(FakeEhSite.BANNED) }
        val error = load(page()).exceptionOrNull()!!
        assertEquals(EhStop.BANNED, error.ehStop())
        assertEquals(60, EhTraffic.shared.minutesLeft(EhStop.BANNED))
        assertTrue(load(page()).isFailure)
        assertEquals(EhStop.BANNED, runCatching { source.fetchFavorites() }.exceptionOrNull()!!.ehStop())
        assertEquals(EhStop.BANNED, runCatching { newSource().getLatestUpdates(1) }.exceptionOrNull()!!.ehStop())
        assertEquals(1, asked.size)
    }

    @Test
    fun `a site that wants a long pause gets it`() = check {
        answer { page("", 503, retryAfter = "600") }
        assertTrue(load(page()).isFailure)
        assertEquals(EhStop.TOO_MANY, load(page()).exceptionOrNull()!!.ehStop())
        assertEquals(1, asked.size)
    }

    @Test
    fun `images from a data saver keep the plain way`() = check {
        answer { page("", 502) }
        val page = Page(0, VIEWER, "https://wsrv.nl/?url=https://h1.hath.network/h/a.jpg")
        assertNull(load(page).exceptionOrNull()!!.ehStop())
        assertEquals(1, asked.size)
    }

    @Test
    fun `the pause between requests holds for pages, not for images`() {
        var clock = 0L
        val traffic = EhTraffic({ clock }, { clock += it })
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor(EhGuard(traffic, { 1000 }, { null }, { clock }))
            .addInterceptor(site)
            .build()
        val times = mutableListOf<Long>()
        answer { times += clock; page("ok") }
        fun ask(url: String) = client.newCall(okhttp3.Request.Builder().url(url).build()).execute().close()
        ask("https://exhentai.org/s/a/1-1")
        ask("https://e-hentai.org/")
        ask("https://h1.hath.network/h/a.jpg")
        ask("https://ehgt.org/a.jpg")
        ask("https://api.e-hentai.org/api.php")
        assertEquals(listOf(0L, 1000L, 1000L, 1000L, 2000L), times)
    }

    private companion object {
        const val PICTURE = "GIF89a"
        const val VIEWER = "https://exhentai.org/s/aaaaaaaaaa/1-1"
    }
}
