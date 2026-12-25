package dev.errnolink.tsuzuki.ehentai

import android.app.Application
import android.content.Context
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.Printer
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.log.EHLogLevel
import exh.log.maybeInjectEHLogger
import exh.pref.DelegateSourcePreferences
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.CopyOnWriteArrayList

/** The login cookies must stay out of the log at the most talkative level, also with the redaction setting off. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class LoginInLogsTest {
    private val previous = Injekt
    private val lines = CopyOnWriteArrayList<String>()
    private val server = LocalServer()

    @Before
    fun setUp() {
        XLog.init(
            LogConfiguration.Builder().logLevel(LogLevel.ALL).build(),
            Printer { _, _, message -> lines += message },
        )
        logLevel(EHLogLevel.EXTREME)
        server.answer = { server.http("200 OK", "hello", "Set-Cookie: sk=$SECRET-sk; path=/") }
    }

    @After
    fun tearDown() {
        logLevel(EHLogLevel.MINIMAL)
        server.close()
        Injekt = previous
    }

    @Test
    fun `the logger of the E-Hentai settings upload hides cookies`() {
        OkHttpClient.Builder().maybeInjectEHLogger().build().ask()
        assertLogged("hello")
    }

    @Test
    fun `the app's network logger hides cookies, also with redaction off`() {
        val context: Context = RuntimeEnvironment.getApplication()
        val preferences = spyk(NetworkPreferences(InMemoryPreferenceStore())) {
            every { redactSensitiveHeaders() } returns TestPreference(false)
        }
        NetworkHelper(context, preferences, DelegateSourcePreferences(InMemoryPreferenceStore())).client.ask()
        assertLogged("200 OK")
    }

    @Test
    fun `the E-Hentai source does not write its cookies down`() {
        val network = mockk<NetworkHelper>()
        every { network.delegateSourcePreferences } returns DelegateSourcePreferences(InMemoryPreferenceStore())
        every { network.client } returns OkHttpClient()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(RuntimeEnvironment.getApplication())
        Injekt.addSingleton(NetworkPreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(network)
        Injekt.addSingleton(DelegateSourcePreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(
            spyk(ExhPreferences(InMemoryPreferenceStore())) {
                every { enableExhentai() } returns TestPreference(true)
                every { memberIdVal() } returns TestPreference("$SECRET-member")
                every { passHashVal() } returns TestPreference("$SECRET-hash")
                every { igneousVal() } returns TestPreference("$SECRET-igneous")
                every { exhSettingsKey() } returns TestPreference("$SECRET-sk")
            },
        )
        var sent: Request? = null
        val chain = mockk<Interceptor.Chain> {
            every { request() } returns Request.Builder().url("https://exhentai.org/").build()
            every { proceed(any()) } answers {
                sent = firstArg()
                mockk<Response>()
            }
        }
        EHentai(EXH_SOURCE_ID, true, RuntimeEnvironment.getApplication()).client.networkInterceptors.last().intercept(chain)

        // The site still gets them
        assertTrue(sent!!.header("Cookie")!!.contains("$SECRET-igneous"))
        assertTrue("$lines", lines.none { SECRET in it })
    }

    private fun OkHttpClient.ask() = newCall(
        Request.Builder().url(server.url).header("Cookie", "ipb_pass_hash=$SECRET; igneous=$SECRET").build(),
    ).execute().use { it.body.string() }

    private fun assertLogged(expected: String) {
        val lines = lines + ShadowLog.getLogs().map { it.msg }
        assertTrue("$lines", lines.any { expected in it })
        assertFalse(lines.filter { SECRET in it }.toString(), lines.any { SECRET in it })
    }

    private fun logLevel(level: EHLogLevel) {
        EHLogLevel::class.java.getDeclaredField("_curLogLevel").apply { isAccessible = true }.setInt(null, level.ordinal)
    }

    private companion object {
        const val SECRET = "s3cret"
    }
}
