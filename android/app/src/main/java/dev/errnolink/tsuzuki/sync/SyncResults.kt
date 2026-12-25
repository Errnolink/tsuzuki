package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.data.library.UpdateFind
import java.util.concurrent.atomic.AtomicInteger

/** Turns the end of a sync into what [SyncActivity] tells. A server that is off is normal, so a sync that nobody asked for tells it late. */
internal object SyncResults {
    private const val SilentFailures = 3
    private val failures = AtomicInteger()

    fun worked(manual: Boolean, brought: List<UpdateFind> = emptyList()) {
        failures.set(0)
        SyncActivity.done(manual, brought)
    }

    /** Counts a failure that waiting may cure, and is true for the first ones of those in a row. */
    fun isEarly(error: Throwable, manual: Boolean): Boolean =
        !manual && SyncFailurePolicy.isHubUnreachable(error) && failures.incrementAndGet() < SilentFailures

    fun failed(error: Throwable, manual: Boolean) {
        if (isEarly(error, manual)) SyncActivity.idle() else SyncActivity.failed(error, manual)
    }
}
