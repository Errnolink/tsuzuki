package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.data.library.UpdateFind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object SyncActivity {
    sealed interface State { val userStarted: Boolean }
    data object Idle : State { override val userStarted = false }
    data class Working(override val userStarted: Boolean) : State
    /** [brought] holds the titles for which other devices sent new chapters. */
    data class Done(val at: Long, override val userStarted: Boolean, val brought: List<UpdateFind> = emptyList()) : State
    data class Failed(val reason: String, override val userStarted: Boolean) : State

    private val current = MutableStateFlow<State>(Idle)
    val state: StateFlow<State> = current.asStateFlow()

    internal fun start(userStarted: Boolean) { current.value = Working(userStarted) }
    internal fun done(userStarted: Boolean, brought: List<UpdateFind> = emptyList()) {
        current.value = Done(System.currentTimeMillis(), userStarted, brought)
    }
    internal fun failed(error: Throwable, userStarted: Boolean) {
        current.value = Failed(error.message ?: error.javaClass.simpleName, userStarted)
    }
    internal fun idle() { current.value = Idle }
}
