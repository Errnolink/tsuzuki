package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.source.model.Page
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okio.Buffer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EhShowPageTest : EhSourceTest() {
    private var api = API
    private fun viewer(n: Int, gid: Int = 77) = "https://exhentai.org/s/hash$n/$gid-$n"

    private fun html(n: String) = "<script>var gid=77;var showkey=\"secret-key\";var api_url = \"$api\";</script>" +
        "<img id=\"img\" src=\"https://h1.hath.network/page-$n.jpg\"><a id=\"loadfail\" onclick=\"return nl('p-$n')\">x</a>"

    private fun json(n: String) = buildJsonObject {
        put("p", 2)
        put("n", "<a onclick=\"return load_image(3, 'k')\">next</a>")
        put("i", "<div>a.jpg :: 1280 x 1800</div>")
        put("i3", "<a><img id=\"img\" src=\"https://h1.hath.network/api-$n.jpg\" onerror=\"this.onerror=null; nl('e-$n')\"></a>")
        put("i6", "<a href=\"#\" id=\"loadfail\" onclick=\"return nl('a-$n')\">Click here</a>")
        put("i7", "<a href=\"https://exhentai.org/fullimg/77/$n/key/a.jpg\">Download original</a>")
    }.toString()

    private fun serve(answerApi: exh.favorites.FakeEhSite.Visit.(n: String) -> okhttp3.Response) = answer { url ->
        if (url.endsWith("api.php")) {
            val sent = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            answerApi(Regex("\"page\":(\\d+)").find(sent)!!.groupValues[1])
        } else {
            page(html(url.substringBefore('?').substringAfterLast('-')))
        }
    }

    private suspend fun image(n: Int, gid: Int = 77) = source.getImageUrl(Page(n - 1, viewer(n, gid)))

    @Test
    fun `the first page brings the key and the others ask the api`() = check {
        serve { page(json(it), type = "application/json") }
        assertEquals("https://h1.hath.network/page-1.jpg", image(1))
        val second = Page(1, viewer(2))
        assertEquals("https://h1.hath.network/api-2.jpg", source.getImageUrl(second))
        assertEquals(viewer(2) + "?nl=a-2", second.url)
        assertEquals(listOf(viewer(1), API), asked)
        val sent = Buffer().also { site.seen[1].request.body!!.writeTo(it) }.readUtf8()
        assertEquals("""{"method":"showpage","gid":77,"page":2,"imgkey":"hash2","showkey":"secret-key"}""", sent)
    }

    @Test
    fun `another server is asked for on the page itself`() = check {
        serve { page(json(it), type = "application/json") }
        image(1)
        val page = Page(1, viewer(2))
        source.getImageUrl(page)
        source.getImageUrl(page)
        assertEquals(viewer(2) + "?nl=a-2", asked.last())
    }

    @Test
    fun `an old key or a 404 falls back to the page, twice per gallery at most`() = check {
        serve { if (it == "2") page("""{"error":"Key mismatch"}""", type = "application/json") else page("", 404) }
        for (n in 1..8) assertEquals("https://h1.hath.network/page-$n.jpg", image(n))
        assertEquals(2, asked.count { it == API })
        assertEquals(8 + 2, asked.size)
    }

    @Test
    fun `an api that never works is left alone, whatever the gallery`() = check {
        serve { page("<html>gone</html>") }
        for (gid in 1..10) for (n in 1..3) image(n, gid)
        assertEquals(3, asked.count { it == API })
    }

    @Test
    fun `a busy api is not followed by a second request`() = check {
        serve { page("", 503) }
        image(1)
        assertTrue(runCatching { image(2) }.isFailure)
        assertEquals(2, asked.size)
    }

    @Test
    fun `the login is never sent to an api somewhere else`() = check {
        api = "https://example.org/api.php"
        serve { page(json(it), type = "application/json") }
        image(1)
        image(2)
        assertEquals(listOf(viewer(1), viewer(2)), asked)
    }

    @Test
    fun `sixteen keys are kept`() {
        val showPage = EhShowPage()
        for (gid in 1..40) showPage.learn(viewer(1, gid), Jsoup.parse(html("1")))
        assertEquals(16, showPage.size)
        assertNull(showPage.request(viewer(2, 1), Headers.headersOf()))
        assertTrue(showPage.request(viewer(2, 40), Headers.headersOf()) != null)
    }

    private companion object {
        const val API = "https://s.exhentai.org/api.php"
    }
}
