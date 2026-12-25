package dev.errnolink.tsuzuki.mangadex

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.errnolink.tsuzuki.data.track.TrackerSignIn
import dev.errnolink.tsuzuki.work.holdOnLowBattery
import dev.errnolink.tsuzuki.work.isHeldByLowBattery
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.md.MangaDexPreferences
import exh.md.handlers.AutoAddTrackers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import java.util.UUID
import java.util.concurrent.TimeUnit

class AutoTrackBackfillJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private var run: AutoTrackBackfill? = null

    override suspend fun doWork(): Result = withIOContext {
        if (isHeldByLowBattery()) return@withIOContext Result.retry()
        val binder = AutoAddTrackers.newBinder()
        val run = AutoTrackBackfill(
            state = AutoTrackState(),
            services = AutoAddTrackers::effectiveServicesNow,
            candidates = AutoTrackLibrary(AutoAddTrackers.serviceTrackerIds())::candidates,
            bind = binder::bind,
            onStart = { setForegroundSafely() },
            onBatch = { linkedAny ->
                setProgress(progressData())
                runCatching { setForeground(getForegroundInfo()) }
                // Only with news: a sync can start a run, and each would start the other
                if (linkedAny) SyncDataJob.startNow(applicationContext)
            },
        ).also { run = it }
        // A run that a sign-in replaced may still be busy with its last title
        when (oneRun.withLock { run.run() }) {
            AutoTrackBackfill.End.Finished -> Result.success(progressData())
            AutoTrackBackfill.End.Later -> Result.retry()
        }
    }

    private val done get() = run?.done ?: 0
    private val total get() = run?.total ?: 0

    private fun progressData() = workDataOf(COMPLETED to done, TOTAL to total)

    override suspend fun getForegroundInfo(): ForegroundInfo = ForegroundInfo(
        NOTIFICATION_ID,
        NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_LIBRARY_PROGRESS)
            .setSmallIcon(R.drawable.ic_tsuzuki)
            .setContentTitle("Linking trackers")
            .setContentText("${groupedCount(done)} / ${groupedCount(total)}")
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", applicationContext.workManager.createCancelPendingIntent(id))
            .build(),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    companion object {
        private const val NAME = "tsuzuki_auto_track_backfill"
        private const val NOTIFICATION_ID = -1804
        private val oneRun = Mutex()
        const val COMPLETED = "completed"
        const val TOTAL = "total"

        fun observe(context: Context) = context.workManager.getWorkInfosForUniqueWorkFlow(NAME)
            .map { work -> work.firstOrNull { !it.state.isFinished } ?: work.maxByOrNull { it.generation } }

        /** [byHand]: the reader asked for it, so a low battery does not hold it back. */
        fun tryStart(context: Context, byHand: Boolean = false): Boolean {
            if (AutoAddTrackers.effectiveServicesNow().isEmpty()) return false
            enqueue(context, ExistingWorkPolicy.KEEP, byHand)
            return true
        }

        /**
         * The reader signed in to [services]. A run that is there starts anew, also when it sleeps after a pause: it keeps its
         * place for the other trackers and takes the new ones from the first title.
         */
        fun onSignIn(context: Context, services: Set<String>) {
            AutoTrackState().signedIn(services)
            enqueue(context, ExistingWorkPolicy.REPLACE)
        }

        private fun enqueue(context: Context, policy: ExistingWorkPolicy, byHand: Boolean = false) {
            context.workManager.enqueueUniqueWork(NAME, policy, request(byHand))
        }

        internal fun request(byHand: Boolean = false, id: UUID? = null) = OneTimeWorkRequestBuilder<AutoTrackBackfillJob>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
            .apply {
                if (!byHand) holdOnLowBattery()
                id?.let(::setId)
            }
            // A minute more after every stop. The usual doubling reaches hours after a few pauses of one run
            .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
            .build()

        fun cancel(context: Context) = context.workManager.cancelUniqueWork(NAME)

        fun progressText(work: WorkInfo?): String? {
            if (work == null) return null
            val data = if (work.state.isFinished) work.outputData else work.progress
            val done = data.getInt(COMPLETED, 0)
            val total = data.getInt(TOTAL, 0)
            return when (work.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting for a network connection"
                WorkInfo.State.RUNNING -> "Linking trackers ${groupedCount(done)} / ${groupedCount(total)}"
                else -> null
            }
        }
    }
}

object AutoTrackStartup {
    fun observeTrackerSignIns(app: Context, scope: CoroutineScope) {
        scope.launchIO {
            MangaDexPreferences().migrateAutoTrackSelection()
            if (AutoAddTrackers.hasAdded()) AutoTrackAddedJob.start(app)
            val serviceFlows = AutoAddTrackers.serviceTrackers().map { (code, tracker) ->
                combine(tracker.isLoggedInFlow, TrackerSignIn.isNeededFlow(tracker)) { signedIn, again -> code to (signedIn && !again) }
            }
            var before: Set<String>? = null
            combine(serviceFlows) { states -> states.filter { it.second }.map { it.first }.toSet() }
                .distinctUntilChanged()
                .collect { signedIn ->
                    val new = signedIn - (before ?: signedIn)
                    before = signedIn
                    if (new.any { it in AutoAddTrackers.effectiveServicesNow() }) AutoTrackBackfillJob.onSignIn(app, new)
                }
        }
    }
}
