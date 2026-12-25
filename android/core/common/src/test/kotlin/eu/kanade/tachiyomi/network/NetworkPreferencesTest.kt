package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class NetworkPreferencesTest {
    private fun agent(version: Int) =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0 Mobile Safari/537.36"

    private fun default(version: String?) = NetworkPreferences(InMemoryPreferenceStore(), { version }).defaultUserAgent().get()

    @Test
    fun `the default user agent names the installed WebView's Chrome version`() {
        assertEquals(agent(147), default("147.0.7390.12"))
        assertEquals(agent(131), default("131.0.6778.39"))
    }

    @Test
    fun `a missing or foreign version falls back to a recent Chrome`() {
        listOf(null, "", "12.1.4.302", "beta").forEach { assertEquals(agent(141), default(it)) }
    }

    @Test
    fun `the version is looked up once and a chosen user agent wins`() {
        var lookups = 0
        val preferences = NetworkPreferences(InMemoryPreferenceStore(), { lookups++; "147.0" })
        repeat(3) { preferences.defaultUserAgent().get() }
        assertEquals(1, lookups)

        val chosen = InMemoryPreferenceStore(sequenceOf(InMemoryPreferenceStore.InMemoryPreference("default_user_agent", "mine", "")))
        assertEquals("mine", NetworkPreferences(chosen, { "147.0" }).defaultUserAgent().get())
    }
}
