package dev.errnolink.tsuzuki.system

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** The maintenance of a start waits for the first library grid; a start that shows none lets it go after [FALLBACK]. */
object StartupRelease {
    private val shown = CompletableDeferred<Unit>()

    fun libraryShown() {
        shown.complete(Unit)
    }

    suspend fun await() {
        withTimeoutOrNull(FALLBACK) { shown.await() }
    }

    private val FALLBACK = 5.seconds
}
