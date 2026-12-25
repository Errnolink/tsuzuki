package dev.errnolink.tsuzuki.sync

import eu.kanade.domain.sync.SyncPreferences
import io.mockk.every
import io.mockk.mockk
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/** Sync preferences over [entries]; the same map again is the same phone after a restart. */
internal fun testSyncPreferences(entries: MutableMap<String, Preference<*>> = mutableMapOf()): SyncPreferences {
    @Suppress("UNCHECKED_CAST")
    fun <T> pref(key: String, default: T) = entries.getOrPut(key) { InMemoryPreference(key, null, default) } as Preference<T>
    return SyncPreferences(
        mockk<PreferenceStore> {
            every { getString(any(), any()) } answers { pref<String>(firstArg(), secondArg()) }
            every { getLong(any(), any()) } answers { pref<Long>(firstArg(), secondArg()) }
            every { getBoolean(any(), any()) } answers { pref<Boolean>(firstArg(), secondArg()) }
            every { getInt(any(), any()) } answers { pref<Int>(firstArg(), secondArg()) }
            every { getStringSet(any(), any()) } answers { pref<Set<String>>(firstArg(), secondArg()) }
        },
    )
}
