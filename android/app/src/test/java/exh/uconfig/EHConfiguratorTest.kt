package exh.uconfig

import android.content.Context
import dev.errnolink.tsuzuki.extension.builtInEhSource
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.favorites.FakeEhSite
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** The upload of the reader's settings to both sites, with a fake site. */
class EHConfiguratorTest {
    private val previous = Injekt
    private val site = FakeEhSite()
    private val key = TestPreference("")
    private val session = TestPreference("")
    private val slot = TestPreference(0)
    private lateinit var configurator: EHConfigurator

    @BeforeEach
    fun setUp() {
        mockkStatic("dev.errnolink.tsuzuki.extension.EhSourceRegistrationKt")
        val sources = mockk<SourceManager>()
        every { sources.builtInEhSource(any(), any()) } answers {
            val ex = thirdArg<Boolean>()
            mockk<EHentai> {
                every { baseUrl } returns if (ex) "https://exhentai.org" else "https://e-hentai.org"
                every { name } returns "EH"
                every { cookiesHeader(any(), any()) } returns "a=b"
                every { spPref() } returns slot
            }
        }
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(sources)
        Injekt.addSingleton(
            spyk(ExhPreferences(InMemoryPreferenceStore())) {
                every { exhSettingsKey() } returns key
                every { exhSessionCookie() } returns session
            },
        )
        configurator = EHConfigurator(mockk<Context>(relaxed = true))
        EHConfigurator::class.java.getDeclaredField("configuratorClient").apply { isAccessible = true }
            .set(configurator, site.client)
        site.answer = {
            when {
                request.form("profile_action") == "create" ->
                    page(PROFILES, cookies = listOf("sk=fromcreate; path=/", "s=session; path=/"))
                request.method == "POST" && request.form("profile_action") == null ->
                    page(PROFILES, cookies = listOf("other=1"))
                else -> page(PROFILES)
            }
        }
    }

    @AfterEach
    fun tearDown() {
        Injekt = previous
        unmockkAll()
    }

    @Test
    fun `every answer is closed`() = runTest {
        configurator.configureAll()
        assertTrue(site.seen.size >= 7) { "${site.seen.size}" }
        assertEquals(0, site.open.get())
    }

    @Test
    fun `every answer is closed when the site refuses the new settings`() = runTest {
        val answer = site.answer
        site.answer = { n ->
            if (request.method == "POST" && request.form("profile_action") == null) page("No", 403) else answer(this, n)
        }
        assertTrue(runCatching { configurator.configureAll() }.isFailure)
        assertEquals(0, site.open.get())
    }

    @Test
    fun `the keys come from the answer that made the profile`() = runTest {
        configurator.configureAll()
        assertEquals("fromcreate", key.get())
        assertEquals("session", session.get())
        assertEquals(1, slot.get())
    }

    private fun Request.form(name: String): String? {
        val body = body as? FormBody ?: return null
        return (0 until body.size).firstOrNull { body.name(it) == name }?.let(body::value)
    }

    private companion object {
        const val PROFILES = "<select name='profile_set'><option value='2'>TachiyomiEH App</option>" +
            "<option value='3'>Mine</option></select>"
    }
}
