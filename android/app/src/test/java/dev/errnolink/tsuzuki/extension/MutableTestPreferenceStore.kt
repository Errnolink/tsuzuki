package dev.errnolink.tsuzuki.extension

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

internal class MutableTestPreferenceStore : PreferenceStore {
    private val backing = mutableMapOf<String, Any?>()

    override fun getString(key: String, defaultValue: String): Preference<String> =
        entry(key, defaultValue)

    override fun getLong(key: String, defaultValue: Long): Preference<Long> =
        entry(key, defaultValue)

    override fun getInt(key: String, defaultValue: Int): Preference<Int> =
        entry(key, defaultValue)

    override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
        entry(key, defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
        entry(key, defaultValue)

    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
        entry(key, defaultValue)

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> = entry(key, defaultValue)

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): Preference<T> = entry(key, defaultValue)

    override fun getAll(): Map<String, *> = backing.toMap()

    @Suppress("UNCHECKED_CAST")
    private fun <T> entry(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow(backing[key] as? T)

        override fun key(): String = key
        override fun get(): T = (backing[key] as? T) ?: defaultValue
        override fun set(value: T) {
            backing[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = backing.containsKey(key) && backing[key] != null
        override fun delete() {
            backing.remove(key)
            flow.value = null
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow.map { it ?: defaultValue }
        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            changes().stateIn(scope, SharingStarted.Eagerly, get())
    }
}
