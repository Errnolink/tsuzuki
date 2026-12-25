package eu.kanade.presentation.webview

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebViewSourceHeadersTest {
    private val source = "https://exhentai.org/g/1/abc/"

    @Test
    fun `pages of the source keep its headers`() {
        assertTrue(sendsSourceHeaders(source, "https://exhentai.org/favorites.php"))
        assertTrue(sendsSourceHeaders(source, "https://EXHENTAI.org/"))
        assertTrue(sendsSourceHeaders("http://comics.example/1", "https://comics.example/2"))
    }

    @Test
    fun `other sites never get them`() {
        assertFalse(sendsSourceHeaders(source, "https://ads.example/click"))
        assertFalse(sendsSourceHeaders(source, "https://exhentai.org.evil.example/"))
        assertFalse(sendsSourceHeaders(source, "https://evil.example/?u=exhentai.org"))
        assertFalse(sendsSourceHeaders(source, "https://exhentai.org@evil.example/"))
        assertFalse(sendsSourceHeaders(source, "https://cdn.exhentai.org/"))
        assertFalse(sendsSourceHeaders(source, "http://exhentai.org/"))
        assertFalse(sendsSourceHeaders(source, "not a url"))
    }
}
