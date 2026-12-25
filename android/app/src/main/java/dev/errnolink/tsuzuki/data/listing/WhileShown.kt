package dev.errnolink.tsuzuki.data.listing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn

/**
 * The state of one row in a long list. It has its first value at once and follows the database only while the row is on
 * screen, and [keepMillis] longer, so that turning the phone or a short scroll back starts nothing new.
 */
internal suspend fun <T> Flow<T>.stateWhileShown(scope: CoroutineScope, keepMillis: Long = 5_000): StateFlow<T> =
    stateIn(scope, SharingStarted.WhileSubscribed(keepMillis), first())
