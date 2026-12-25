package dev.errnolink.tsuzuki.ehentai

import android.content.Context
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Page
import exh.uconfig.EHConfigurator
import io.mockk.mockk
import okhttp3.Dns
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** The login goes to the two sites and nowhere else. Every host here is a server on this machine. */
class EhLoginCookiesTest : EhSourceTest() {
    private val server = LocalServer()
    private val port = server.url.trimEnd('/').substringAfterLast(':')
    private val local = Dns { listOf(InetAddress.getLoopbackAddress()) }
    override val http = OkHttpClient.Builder().dns(local).build()

    /** Host and path of every request, and whether the login was with it. */
    private val seen get() = server.heads.map { address(it) to hasLogin(it) }

    @After
    fun closeServer() = server.close()

    @Test
    fun `both sites and their subdomains get the login`() {
        val pages = listOf("exhentai.org/", "e-hentai.org/", "api.e-hentai.org/api.php", "forums.e-hentai.org/")
        serve { server.http("200 OK", "fine") }
        pages.forEach { open(it) }
        assertEquals(pages.map { it to true }, seen)
    }

    @Test
    fun `a thumbnail on ExHentai's subdomain still loads`() {
        serve { if (hasLogin(it)) server.http("200 OK", "thumbnail") else server.http("403 Forbidden", "") }
        assertEquals("thumbnail", open("s.exhentai.org/t/ab/cd/abcd-1.jpg"))
    }

    @Test
    fun `other servers do not get the login`() {
        val others = listOf(
            "abc.hath.network/h/1.jpg",
            "ehgt.org/ab/cd.jpg",
            "saver.example/?url=x",
            "notexhentai.org/",
            "exhentai.org.example/",
        )
        serve { server.http("200 OK", "fine") }
        others.forEach { assertEquals("fine", open(it)) }
        assertEquals(others.map { it to false }, seen)
        assertTrue("${server.heads}", server.heads.flatten().none { it.startsWith("Cookie", true) })
    }

    @Test
    fun `an original starts at the site with the login and arrives from an image server without it`() = check {
        val fullimg = "exhentai.org/fullimg/1/1/key/1.png"
        serve {
            when {
                address(it) != fullimg -> server.http("200 OK", "GIF89a original")
                hasLogin(it) -> redirect("abc.hath.network/h/1.png")
                else -> server.http("403 Forbidden", "")
            }
        }
        val page = Page(0, "http://exhentai.org:$port/s/abc/1-1", "http://exhentai.org:$port/fullimg/1/1/key/1.png")
        assertEquals("GIF89a original", source.getImage(page).use { it.body.string() })
        assertEquals(listOf(fullimg to true, "abc.hath.network/h/1.png" to false), seen)
    }

    @Test
    fun `the login comes back when a redirect returns to the site`() {
        serve {
            when (address(it)) {
                "e-hentai.org/a" -> redirect("other.example/b")
                "other.example/b" -> redirect("exhentai.org/c")
                else -> server.http("200 OK", "fine")
            }
        }
        assertEquals("fine", open("e-hentai.org/a"))
        assertEquals(listOf("e-hentai.org/a" to true, "other.example/b" to false, "exhentai.org/c" to true), seen)
    }

    @Test
    fun `the settings upload does not take the login along to another host`() {
        val client = EHConfigurator::class.java.getDeclaredField("configuratorClient").apply { isAccessible = true }
            .get(EHConfigurator(mockk<Context>())) as OkHttpClient
        serve { if (address(it) == "e-hentai.org/a") redirect("other.example/b") else server.http("200 OK", "fine") }
        client.newBuilder().dns(local).build()
            .newCall(GET("http://e-hentai.org:$port/a", headersOf("Cookie", source.cookiesHeader())))
            .execute().close()
        assertEquals(listOf("e-hentai.org/a" to true, "other.example/b" to false), seen)
    }

    @Test
    fun `without a login nothing of one is sent`() {
        loggedIn.set(false)
        serve { server.http("200 OK", "fine") }
        open("e-hentai.org/")
        assertFalse(seen.single().second)
    }

    private fun open(address: String) = source.client
        .newCall(GET("http://" + address.replaceFirst("/", ":$port/"), source.headers))
        .execute().use { it.body.string() }

    private fun serve(answer: (List<String>) -> String) {
        server.answer = { answer(server.heads[it - 1]) }
    }

    private fun redirect(address: String) =
        server.http("302 Found", "", "Location: http://" + address.replaceFirst("/", ":$port/"))

    private fun address(head: List<String>) =
        head.first { it.startsWith("Host: ") }.removePrefix("Host: ").removeSuffix(":$port") + head[0].split(" ")[1]

    private fun hasLogin(head: List<String>) = head.any { it.startsWith("Cookie: ") && "ipb_pass_hash=secret" in it }
}
