package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.util.system.WebViewUtil
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class NetworkPreferences(
    private val preferenceStore: PreferenceStore,
    webViewVersion: () -> String? = { null },
) {
    private val webViewUserAgent by lazy { WebViewUtil.chromeUserAgent(webViewVersion()) }

    /* KMK --> fun verboseLogging(): Preference<Boolean> {
        return preferenceStore.getBoolean("verbose_logging", verboseLogging)
    } KMK <-- */

    fun dohProvider(): Preference<Int> {
        return preferenceStore.getInt("doh_provider", -1)
    }

    // KMK -->
    fun redactSensitiveHeaders(): Preference<Boolean> {
        return preferenceStore.getBoolean("redact_sensitive_headers", true)
    }
    // KMK <--

    fun defaultUserAgent(): Preference<String> {
        return preferenceStore.getString(
            "default_user_agent",
            webViewUserAgent,
        )
    }
}
