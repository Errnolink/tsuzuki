package dev.errnolink.tsuzuki.update

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class UpdatePreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun autoUpdate(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_auto_update_app", true)

    fun lastAppCheck(): Preference<Long> =
        preferenceStore.getLong("pref_last_app_update_check", 0L)

    /** The API level the reader was last told a newer release needs, so that it is said once. */
    fun saidNeedsSdk(): Preference<Int> =
        preferenceStore.getInt(Preference.appStateKey("app_update_said_needs_sdk"), 0)

    /** What downloaded APKs needed that this phone could not install, by download address. */
    fun learnedSdks(): Map<String, Int> =
        learned().get().associate { it.substringAfter(' ') to it.substringBefore(' ').toInt() }

    fun learnSdk(downloadUrl: String, sdk: Int) {
        learned().set(learned().get() + "$sdk $downloadUrl")
    }

    private fun learned(): Preference<Set<String>> =
        preferenceStore.getStringSet(Preference.appStateKey("app_update_learned_sdks"), emptySet())
}
