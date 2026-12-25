package dev.errnolink.tsuzuki.data.track

import android.app.Application
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.Printer
import dev.errnolink.tsuzuki.ehentai.LocalServer
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import exh.log.EHLogLevel
import exh.pref.DelegateSourcePreferences
import io.mockk.every
import io.mockk.spyk
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.net.InetAddress

/** The network log at its most talkative and with redaction off: a tracker's token stays out, all else is as before. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class TrackerTokenInNetworkLogTest {
    private val server = LocalServer()

    @After
    fun tearDown() {
        logLevel(EHLogLevel.MINIMAL)
        server.close()
    }

    @Test
    fun `a tracker's token and code never reach the network log`() {
        XLog.init(LogConfiguration.Builder().logLevel(LogLevel.ALL).build(), Printer { _, _, _ -> })
        logLevel(EHLogLevel.EXTREME)
        server.answer = { server.http("200 OK", "hello") }
        val preferences = spyk(NetworkPreferences(InMemoryPreferenceStore())) {
            every { redactSensitiveHeaders() } returns TestPreference(false)
        }
        val client = NetworkHelper(RuntimeEnvironment.getApplication(), preferences, DelegateSourcePreferences(InMemoryPreferenceStore()))
            .client.newBuilder().dns { listOf(InetAddress.getLoopbackAddress()) }.build()

        fun log(host: String): String {
            ShadowLog.clear()
            val url = server.url.toHttpUrl().newBuilder().host(host).addQueryParameter("code", "s3cret-code").build()
            client.newCall(Request.Builder().url(url).header("Authorization", "Bearer s3cret")
                .header("X-Algolia-API-Key", "algolia-key").build()).execute().use { it.body.string() }
            return ShadowLog.getLogs().joinToString("\n") { it.msg }
        }

        listOf(
            "graphql.anilist.co", "api.myanimelist.net", "myanimelist.net", "shikimori.io", "api.bgm.tv", "bgm.tv", "kitsu.app",
            "api.mangaupdates.com", "comick.dev", "api.comick.dev", "auth.mangadex.org", "mangabaka.org", "api.mangabaka.org",
        ).forEach {
            val log = log(it)
            assertTrue("$it is logged", "200 OK" in log)
            assertEquals("$it: $log", false, "s3cret" in log)
        }
        assertTrue("the setting still does what it says elsewhere", "Bearer s3cret" in log("example.org"))
        assertEquals("Kitsu's search key", false, "algolia-key" in log("awqo5j657s-dsn.algolia.net"))
    }

    private fun logLevel(level: EHLogLevel) {
        EHLogLevel::class.java.getDeclaredField("_curLogLevel").apply { isAccessible = true }.setInt(null, level.ordinal)
    }
}
