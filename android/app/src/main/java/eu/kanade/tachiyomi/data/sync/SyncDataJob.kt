package eu.kanade.tachiyomi.data.sync

import dev.errnolink.tsuzuki.data.merge.store.MergeConversionStart
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import dev.errnolink.tsuzuki.sync.HubContact
import dev.errnolink.tsuzuki.sync.HubLan
import dev.errnolink.tsuzuki.sync.HubLiveSync
import dev.errnolink.tsuzuki.sync.SyncActivity
import dev.errnolink.tsuzuki.sync.SyncFailurePolicy
import dev.errnolink.tsuzuki.sync.SyncHealth
import dev.errnolink.tsuzuki.sync.SyncResults
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SyncDataJob(private val context: Context, workerParams: WorkerParameters) : CoroutineWorker(context, workerParams) {
    private val manual = TAG_MANUAL in tags
    private val notifier by lazy { SyncNotifier(context) }
    private val syncStatus: SyncStatus = Injekt.get()
    private val prefs: SyncPreferences = Injekt.get()

    override suspend fun doWork(): Result {
        if (MergeConversionStart.running) return Result.retry()
        if (!manual && !prefs.isPairedHub() && (!context.isOnline() || context.workManager.isRunning(TAG_MANUAL))) {
            return Result.retry()
        }
        if (manual) setForegroundSafely()
        syncLock.withLock {
            var runs = 0
            do {
                if (!runOnce()) break
                runs++
            } while (!manual && runs < MAX_FOLLOW_UPS && pendingFollowUp.compareAndSet(true, false))
        }
        return Result.success()
    }

    private suspend fun runOnce(): Boolean {
        var seen: HubContact? = null
        var manager: SyncManager? = null
        val health = SyncHealth(prefs)
        try {
            if (!prefs.isSyncEnabled()) return false
            if (!manual && prefs.isPairedHub()) {
                seen = HubLiveSync.forWorker(context, prefs) ?: return false
            }
            manager = SyncManager(context, userStarted = manual)
            if (seen != null && !manager.needsHubSync(seen)) {
                HubLiveSync.gate.acknowledged(seen, prefs.syncCursor().get())
                health.succeeded()
                return true
            }
            if (manual) syncStatus.start()
            SyncActivity.start(manual)
            manager.syncData(seen)
            health.succeeded()
            if (seen != null) {
                HubLiveSync.gate.acknowledged(seen, prefs.syncCursor().get())
            } else if (prefs.isPairedHub()) {
                HubLiveSync.gate.succeeded()
            }
            SyncResults.worked(manual, manager.brought)
            return true
        } catch (e: CancellationException) {
            SyncActivity.idle()
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            SyncFailurePolicy.report(
                e, manual, seen, HubLiveSync.gate, health,
                answered = seen != null || manager?.answered == true,
                left = seen != null && HubLan(context).let { lan -> lan.active()?.let(lan::key) } != seen.network,
                early = seen == null && SyncResults.isEarly(e, manual),
            ) { notifier.showSyncError(it) }
            return false
        } finally {
            if (manual) syncStatus.stop()
        }
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        Notifications.ID_SYNC_PROGRESS,
        notifier.showSyncProgress().build(),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    companion object {
        const val TAG_JOB = "SyncDataJob"
        private const val TAG_AUTO = "$TAG_JOB:auto"
        const val TAG_MANUAL = "$TAG_JOB:manual"
        private const val UNIQUE_PERIODIC = "$TAG_JOB:periodic"
        private const val UNIQUE_PUSH = "$TAG_JOB:push"
        private const val UNIQUE_LATER = "$TAG_JOB:later"
        const val OPEN_DELAY_SECONDS = 5L
        private const val MIN_PERIODIC_MINUTES = 15L
        private val networkConstraint = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private val pendingFollowUp = AtomicBoolean(false)
        private const val MAX_FOLLOW_UPS = 3
        private val syncLock = Mutex()

        suspend fun isRunning(context: Context): Boolean = context.workManager.isRunning(TAG_JOB)

        fun setupTask(context: Context, prefInterval: Int? = null) {
            val prefs = Injekt.get<SyncPreferences>()
            val interval = prefInterval ?: prefs.syncInterval().get()
            val wm = context.workManager
            wm.cancelUniqueWork(TAG_AUTO)
            if (interval > 0) {
                val request = PeriodicWorkRequestBuilder<SyncDataJob>(
                    interval.toLong().coerceAtLeast(MIN_PERIODIC_MINUTES), TimeUnit.MINUTES, 5, TimeUnit.MINUTES,
                )
                    // Not "unmetered": Android counts most VPNs and local ad blockers as metered.
                    // Away from the LAN the job ends at once.
                    .setConstraints(networkConstraint)
                    .addTag(TAG_JOB).addTag(TAG_AUTO).addTag(UNIQUE_PERIODIC)
                    .build()
                wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                wm.cancelUniqueWork(UNIQUE_PERIODIC)
            }
        }

        suspend fun startNow(context: Context, manual: Boolean = false, delaySeconds: Long = 0) {
            // The job looks for the PC itself. After a failure it waits until the PC may be asked again.
            val blockedMs = if (!manual && Injekt.get<SyncPreferences>().isPairedHub()) {
                HubLiveSync.pushDelayMs(context) ?: return
            } else {
                0L
            }
            val wm = context.workManager
            if (!manual && wm.isRunning(TAG_AUTO)) {
                pendingFollowUp.set(true)
                return
            }
            val request = OneTimeWorkRequestBuilder<SyncDataJob>()
                .addTag(TAG_JOB)
                .addTag(if (manual) TAG_MANUAL else TAG_AUTO)
                .apply {
                    if (!manual) setConstraints(networkConstraint)
                    if (blockedMs > 0) {
                        setInitialDelay(blockedMs + 1_000L, TimeUnit.MILLISECONDS)
                    } else if (delaySeconds > 0) {
                        setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                    } else if (manual || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        // Expedited workers before Android 12 require a foreground notification.
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    }
                }
                .build()
            // A waiting job has its own name, or it would hold up the push once the PC is back.
            val name = when {
                manual -> TAG_MANUAL
                blockedMs > 0 -> UNIQUE_LATER
                else -> UNIQUE_PUSH
            }
            wm.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            context.workManager.cancelAllWorkByTag(TAG_JOB)
            pendingFollowUp.set(false)
            if (Injekt.get<SyncPreferences>().isSyncEnabled()) setupTask(context)
        }
    }
}
