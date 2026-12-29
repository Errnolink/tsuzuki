package dev.errnolink.tsuzuki.data.track

import android.app.Application
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.data.track.myanimelist.dto.MALOAuth
import exh.md.network.MangaDexAuthInterceptor
import exh.md.network.MangaDexLoginHelper
import exh.md.utils.MdUtil
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import logcat.LogcatLogger
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** MangaDex sends a token answer that cannot be read: the text of that error quotes the token. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class MangaDexTokenInLogTest {
    private val lines = CopyOnWriteArrayList<String>()
    private val logger = object : LogcatLogger {
        override fun log(priority: LogPriority, tag: String, message: String) { lines += message }
    }
    private var asked = 0
    private val preferences = TrackPreferences(AndroidPreferenceStore(RuntimeEnvironment.getApplication()))
    private val mdList = mockk<MdList>(relaxed = true) { every { id } returns 60L }

    private fun client(vararg interceptors: okhttp3.Interceptor) = OkHttpClient.Builder().apply { interceptors.forEach(::addInterceptor) }
        .addInterceptor { chain ->
            val token = "token" in chain.request().url.encodedPath
            if (token) asked++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((if (token) """{"access_token":"SECRET-access","refresh_token":null}""" else "{}").toResponseBody()).build()
        }.build()

    @Before
    fun setUp() {
        LogcatLogger.install()
        LogcatLogger.loggers += logger
    }

    @After
    fun tearDown() {
        LogcatLogger.loggers -= logger
    }

    @Test
    fun `an unreadable sign-in answer is logged without its text`() {
        val helper = MangaDexLoginHelper(client(), Headers.headersOf(), preferences, mdList, mockk(relaxed = true))
        assertFalse(runBlocking { helper.login("SECRET-code", "SECRET-verifier") })
        io.mockk.verify(exactly = 0) { mdList.logout() }
        assertTrue("$lines", lines.any { "Error logging in" in it })
        assertTrue("$lines", lines.none { "SECRET" in it })
    }

    @Test
    fun `an unreadable renewal keeps the login, asks once and says so without the text`() {
        val old = MALOAuth("Bearer", "old-refresh", "old-access", 3600, 1)
        MdUtil.saveOAuth(preferences, mdList, old)
        val client = client(MangaDexAuthInterceptor(preferences, mdList))
        val error = runCatching { client.newCall(Request.Builder().url("https://api.mangadex.org/user/me").build()).execute() }.exceptionOrNull()
        assertTrue("$error", error is IOException)
        assertFalse(error!!.stackTraceToString(), "SECRET" in error.stackTraceToString())
        assertEquals("the refresh token may be used up, so it is not sent again", 1, asked)
        assertEquals("old-refresh", MdUtil.loadOAuth(preferences, mdList)!!.refreshToken)
    }
}
