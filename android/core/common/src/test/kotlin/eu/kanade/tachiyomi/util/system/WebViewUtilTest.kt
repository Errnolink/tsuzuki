package eu.kanade.tachiyomi.util.system

import android.webkit.CookieManager
import android.webkit.WebView
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.Test

class WebViewUtilTest {
    @Test
    fun `default settings let a page's embedded sites set cookies`() {
        val cookies = mockk<CookieManager>(relaxed = true)
        val webView = mockk<WebView>(relaxed = true)
        mockkStatic(CookieManager::class)
        try {
            every { CookieManager.getInstance() } returns cookies
            webView.setDefaultSettings()
        } finally {
            unmockkStatic(CookieManager::class)
        }
        verify(exactly = 1) { cookies.setAcceptThirdPartyCookies(webView, true) }
    }
}
