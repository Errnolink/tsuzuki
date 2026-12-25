package dev.errnolink.tsuzuki.mangadex

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.util.system.workManager
import exh.md.handlers.AutoAddTrackers
import java.util.concurrent.TimeUnit

/** Links the titles that were added while MangaDex or a tracker could not be reached, once there is a network. */
class AutoTrackAddedJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (AutoAddTrackers.linkAdded()) Result.success() else Result.retry()

    companion object {
        fun start(context: Context) {
            context.workManager.enqueueUniqueWork(
                "tsuzuki_auto_track_added",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AutoTrackAddedJob>()
                    .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }
}
