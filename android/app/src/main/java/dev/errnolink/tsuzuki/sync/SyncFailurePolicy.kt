package dev.errnolink.tsuzuki.sync

import java.io.IOException

internal class SyncRestoreFailure(cause: Throwable? = null) :
    IllegalStateException(cause?.message ?: "Could not restore all synced entries", cause)

internal object SyncFailurePolicy {
    fun isHubUnreachable(error: Throwable): Boolean = error is IOException

    /** [answered] is true when the PC or server was reached in this run, [left] when the phone has left its network since, [early] when it is too soon to tell. */
    suspend fun report(
        error: Exception,
        manual: Boolean,
        seen: HubContact?,
        gate: HubGate,
        health: SyncHealth,
        answered: Boolean = seen != null,
        left: Boolean = false,
        early: Boolean = false,
        notify: (String?) -> Unit,
    ) {
        val shown = !(left && SyncHealth.isUnreachable(error)) && health.failed(error, answered)
        if ((seen != null || early) && !shown && error !is SyncRestoreFailure) {
            SyncActivity.idle()
        } else {
            SyncActivity.failed(error, manual)
        }
        if (seen != null) gate.failed(seen)
        if (manual) notify(error.message)
    }
}
