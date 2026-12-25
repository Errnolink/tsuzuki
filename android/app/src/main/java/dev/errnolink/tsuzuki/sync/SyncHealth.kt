package dev.errnolink.tsuzuki.sync

import eu.kanade.domain.sync.SyncPreferences
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException

/** The other side answered and turned down the key or password. */
class SyncRefused(message: String) : IllegalStateException(message)

enum class SyncTrouble { Refused, Dropped, Restore, Other }

/**
 * Remembers on this phone when sync keeps failing, so Settings can say so after a restart too.
 * A PC or server that can't be reached is off or away: that is never trouble.
 */
internal class SyncHealth(private val prefs: SyncPreferences) {

    /** [answered] is true when the other side was reached just before. Returns whether the trouble is now shown. */
    fun failed(error: Throwable, answered: Boolean): Boolean {
        val trouble = when {
            error is SyncRestoreFailure -> SyncTrouble.Restore
            error is SyncRefused -> SyncTrouble.Refused
            !isUnreachable(error) -> SyncTrouble.Other
            answered -> SyncTrouble.Dropped
            else -> return false
        }
        val count = prefs.syncFailures.get() + 1
        prefs.syncFailures.set(count)
        // A connection that breaks off can be a PC going to sleep, so it takes one more.
        if (count < if (trouble == SyncTrouble.Dropped) 3 else 2) return false
        prefs.syncTrouble.set(trouble.name)
        return true
    }

    /** At the saved address of an absent PC anything may answer, so only a refusal or an announced PC counts. */
    fun probeFailed(error: Throwable, announced: Boolean) {
        if (error !is SyncRefused && (!announced || isUnreachable(error))) return
        if (failed(error, answered = false) && SyncActivity.state.value !is SyncActivity.Working) {
            SyncActivity.failed(error, userStarted = false)
        }
    }

    fun succeeded() {
        prefs.syncFailures.delete()
        prefs.syncTrouble.delete()
    }

    companion object {
        fun isUnreachable(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any {
            it is SocketException || it is UnknownHostException || it is InterruptedIOException || it is EOFException ||
                it.javaClass == IOException::class.java
        }
    }
}

/** Titles that can't be saved are delivered twice; after that they no longer hold up everything else. */
internal class PartialRestore(private val prefs: SyncPreferences) {

    /** Whether the sync that started at [cursor] may be acknowledged although titles are missing. */
    fun accept(cursor: Long): Boolean {
        if (prefs.restoreFailedAt.get() != cursor) {
            prefs.restoreFailedAt.set(cursor)
            return false
        }
        prefs.titlesMissing.set(true)
        return true
    }

    /** Only a full exchange delivers the missing titles again, so only that one can prove they arrived. */
    fun clean(full: Boolean) {
        prefs.restoreFailedAt.delete()
        if (full) prefs.titlesMissing.delete()
    }
}
