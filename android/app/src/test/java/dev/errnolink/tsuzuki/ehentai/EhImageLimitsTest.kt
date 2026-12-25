package dev.errnolink.tsuzuki.ehentai

import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import eu.kanade.tachiyomi.source.model.Page
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EhImageLimitsTest : EhSourceTest() {
    private fun home(box: String) =
        "<div class=\"stuffbox\"><h2>EHTracker</h2><div class=\"homebox\"><p>Nothing</p></div><h2>Image Limits</h2><div class=\"homebox\">$box</div></div>"

    private val normal = home(
        "<p>You are currently at <strong>1,234</strong> towards a limit of <strong>5,000</strong>.</p>" +
            "<p>This regenerates at a rate of <strong>3</strong> per minute.</p>" +
            "<p>You can reset your image quota by spending <strong>1,200</strong> GP.</p>",
    )

    private fun parse(html: String) = EhImageLimits.parse(Jsoup.parse(html))

    @Test
    fun `the overview is read in numbers`() {
        assertEquals(EhImageLimits.Count(1234, 5000, 3, 1200), parse(normal))
    }

    @Test
    fun `after a reset the numbers are still found`() {
        val page = home("<p>Image limit was successfully reset.</p><p>You are currently at <strong>0</strong> towards a limit of <strong>5000</strong>.</p>")
        assertEquals(EhImageLimits.Count(0, 5000, null, null), parse(page))
    }

    @Test
    fun `a restricted address is told in the site's words`() {
        val page = home("<p>This IP address has a restricted quota and cannot load more images.</p>")
        assertEquals(EhImageLimits.Words("This IP address has a restricted quota and cannot load more images."), parse(page))
    }

    @Test
    fun `a login page is no overview`() {
        assertNull(parse("<form><input name='UserName'></form>"))
    }

    @Test
    fun `room under the limit opens the pages again`() = check {
        answer { page(if ("home.php" in it) normal else "<img id=\"img\" src=\"https://ehgt.org/g/509.gif\">") }
        assertTrue(runCatching { source.getImageUrl(Page(0, VIEWER)) }.isFailure)
        assertEquals(10, EhTraffic.shared.minutesLeft(EhStop.IMAGE_LIMIT))
        source.getImageLimits()
        assertNull(EhTraffic.shared.minutesLeft(EhStop.IMAGE_LIMIT))
        assertEquals(2, asked.size)
    }

    private fun viewer() = "<img id=\"img\" src=\"https://h1.hath.network/small.jpg\"><a id=\"loadfail\" onclick=\"return nl('k')\">x</a>" +
        "<div id=\"i7\"><a href=\"https://exhentai.org/fullimg/1/1/key/a.png\">Download original 3000 x 4000 5 MB</a></div>"

    @Test
    fun `originals are only loaded when they are chosen, by someone logged in, without a data saver`() = check {
        answer { page(viewer()) }
        suspend fun address() = source.getImageUrl(Page(0, VIEWER))
        assertEquals(SMALL, address())
        originals.set(true)
        assertEquals(ORIGINAL, address())
        loggedIn.set(false)
        assertEquals(SMALL, address())
        loggedIn.set(true)
        dataSaver.set(DataSaver.WSRV_NL)
        assertEquals(SMALL, address())
    }

    @Test
    fun `a failed original is never replaced by a smaller image`() = check {
        originals.set(true)
        var tries = 0
        answer { url ->
            when {
                "/fullimg/" !in url -> page(viewer())
                ++tries < 3 -> page("", 502)
                else -> page("GIF89a png", type = "image/png")
            }
        }
        val page = Page(0, VIEWER)
        page.imageUrl = source.getImageUrl(page)
        assertEquals("GIF89a png", source.getImage(page).use { it.body.string() })
        assertEquals(listOf(VIEWER, ORIGINAL, ORIGINAL, ORIGINAL), asked)
    }

    @Test
    fun `an original that costs too much says so and stops`() = check {
        originals.set(true)
        answer { page(if ("/fullimg/" in it) "Downloading original files of this gallery requires GP, and you do not have enough." else viewer()) }
        val page = Page(0, VIEWER)
        page.imageUrl = source.getImageUrl(page)
        val error = runCatching { source.getImage(page) }.exceptionOrNull()!!
        assertEquals(EhStop.REFUSED, error.ehStop())
        assertTrue(error.message, "requires GP" in error.message!!)
        assertEquals(2, asked.size)
    }

    private companion object {
        const val VIEWER = "https://exhentai.org/s/aaaaaaaaaa/1-1"
        const val SMALL = "https://h1.hath.network/small.jpg"
        const val ORIGINAL = "https://exhentai.org/fullimg/1/1/key/a.png"
    }
}
