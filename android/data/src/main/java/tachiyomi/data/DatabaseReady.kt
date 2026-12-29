package tachiyomi.data

import kotlinx.coroutines.CompletableDeferred

/** What every reader waits for once: the repair of rows an older version left incomplete. Nobody armed it, nobody waits. */
class DatabaseReady {
    @Volatile
    private var pending: CompletableDeferred<Unit>? = null

    fun repairPending(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { pending = it }

    suspend fun awaitRepaired() {
        pending?.join()
    }
}
