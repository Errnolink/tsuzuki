package eu.kanade.tachiyomi.data.download

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference

/** A preference that remembers and tells of its changes. */
class TestPreference<T>(private val default: T) : Preference<T> {
    private val value = MutableStateFlow(default)
    override fun key() = "test"
    override fun get(): T = value.value
    override fun set(value: T) { this.value.value = value }
    override fun isSet() = value.value != default
    override fun delete() { value.value = default }
    override fun defaultValue() = default
    override fun changes(): Flow<T> = value
    override fun stateIn(scope: CoroutineScope): StateFlow<T> = value.stateIn(scope, SharingStarted.Eagerly, get())
}
