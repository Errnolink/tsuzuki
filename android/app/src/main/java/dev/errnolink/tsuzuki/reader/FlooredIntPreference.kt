package dev.errnolink.tsuzuki.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference

class FlooredIntPreference(
    private val stored: Preference<Int>,
    private val floor: Int,
) : Preference<Int> by stored {
    override fun get(): Int = stored.get().coerceAtLeast(floor)

    override fun set(value: Int) = stored.set(value.coerceAtLeast(floor))

    override fun changes(): Flow<Int> = stored.changes().map { it.coerceAtLeast(floor) }

    override fun stateIn(scope: CoroutineScope): StateFlow<Int> =
        changes().stateIn(scope, SharingStarted.Eagerly, get())
}
