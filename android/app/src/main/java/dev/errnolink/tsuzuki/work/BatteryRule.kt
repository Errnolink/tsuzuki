package dev.errnolink.tsuzuki.work

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.work.BackoffPolicy
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import androidx.work.WorkRequest
import dev.errnolink.tsuzuki.mangadex.AutoTrackBackfillJob
import dev.errnolink.tsuzuki.mangadex.FollowsSyncJob
import exh.md.MangaDexPreferences
import dev.errnolink.tsuzuki.mangadex.TrackingSyncJob
import dev.errnolink.tsuzuki.update.AppUpdateCheckWorker
import dev.errnolink.tsuzuki.update.AppUpdateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.util.system.workManager
import exh.eh.EHentaiUpdateWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.guava.await
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit

/**
 * Background work does not start on a low battery, unless the phone is charging.
 *
 * Never `requiresBatteryNotLow` for this: Android starts such a job on any phone that charges. WorkManager looks at the level
 * only, keeps what it read first until a BATTERY_OKAY broadcast, and stops the job as soon as it runs in the foreground. The two
 * repeat that without a pause. Here the job reads the battery afresh when it starts, and one that is held back comes again
 * after its backoff time.
 */
object BatteryRule {
    internal const val TAG = "hold_on_low_battery"
    private const val LOW_PERCENT = 15

    internal fun isLowAndNotCharging(context: Context): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) return false
        // Unknown is a device without a battery.
        val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        if (status == BatteryManager.BATTERY_STATUS_UNKNOWN || status == BatteryManager.BATTERY_STATUS_CHARGING) return false
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return level >= 0 && scale > 0 && level * 100 <= LOW_PERCENT * scale
    }

    /** Work from before this rule keeps its place and its next time, only the rule changes. */
    suspend fun renewOldWork(context: Context) {
        try {
            val wm = context.workManager
            val old = wm.getWorkInfos(
                WorkQuery.fromStates(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED),
            ).await().filter { it.constraints.requiresBatteryNotLow() }
            // WorkManager tags every request with the class name of its worker.
            fun of(worker: Class<out ListenableWorker>) = old.filter { worker.name in it.tags }

            if (of(BackupCreateJob::class.java).isNotEmpty()) BackupCreateJob.setupTask(context)
            if (of(AppUpdateCheckWorker::class.java).isNotEmpty()) AppUpdateJob.setupDailyTask(context)
            if (of(TrackingSyncJob::class.java).isNotEmpty()) TrackingSyncJob.ensureScheduled(context)
            if (of(FollowsSyncJob::class.java).isNotEmpty()) {
                FollowsSyncJob.schedulePeriodic(context, MangaDexPreferences().followsSyncEnabled().get())
            }
            if (of(EHentaiUpdateWorker::class.java).isNotEmpty()) EHentaiUpdateWorker.scheduleBackground(context)
            of(AutoTrackBackfillJob::class.java).forEach { wm.updateWork(AutoTrackBackfillJob.request(id = it.id)).await() }

            val library = of(LibraryUpdateJob::class.java)
            library.filter { it.periodicityInfo == null }
                .forEach { wm.updateWork(LibraryUpdateJob.smartRequest(it.initialDelayMillis, it.id)).await() }
            if (library.any { it.periodicityInfo != null }) LibraryUpdateJob.setupTask(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Could not renew work with the old battery rule" }
        }
    }
}

/**
 * For work that starts by itself, not for what the reader starts by hand. The job calls [isHeldByLowBattery] first.
 * Another backoff time goes after this call.
 */
internal fun <B : WorkRequest.Builder<B, *>> B.holdOnLowBattery(): B =
    addTag(BatteryRule.TAG).setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)

internal fun ListenableWorker.isHeldByLowBattery(): Boolean =
    BatteryRule.TAG in tags && BatteryRule.isLowAndNotCharging(applicationContext)
