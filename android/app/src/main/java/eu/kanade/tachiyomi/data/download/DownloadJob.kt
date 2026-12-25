package eu.kanade.tachiyomi.data.download

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.lifecycle.asFlow
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.errnolink.tsuzuki.data.download.DownloadOwner
import dev.errnolink.tsuzuki.data.download.DownloadTransferJob
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * This worker is used to manage the downloader. The system can decide to stop the worker, in
 * which case the downloader is also stopped. It's also stopped while there's no network available.
 */
class DownloadJob(private val context: Context, workerParams: WorkerParameters) : CoroutineWorker(context, workerParams) {

    private val downloadManager: DownloadManager = Injekt.get()
    private val downloadPreferences: DownloadPreferences = Injekt.get()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS,
            // Tsuzuki: the one the downloader updates, so there is never a second
            downloadManager.progressNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    // Tsuzuki -->
    override suspend fun doWork(): Result {
        val owner = DownloadOwner(transfer = false)
        // A transfer has the queue and does the same work
        if (!owner.take()) return Result.success()
        return try {
            download(owner)
        } finally {
            owner.release()
        }
    }
    // Tsuzuki <--

    private suspend fun download(owner: DownloadOwner): Result {
        val networkCheck = checkNetworkState(
            applicationContext.activeNetworkState(),
            downloadPreferences.downloadOnlyOverWifi().get(),
        )
        if (!networkCheck) {
            return Result.failure()
        }
        // Tsuzuki: after a restart the queue comes back a moment after the app
        downloadManager.awaitRestored()
        val active = downloadManager.isRunning || downloadManager.downloaderStart()

        if (!active) {
            return Result.success()
        }

        try {
            setForegroundSafely()

            coroutineScope {
                val networkWatcher = combine(
                    applicationContext.networkStateFlow(),
                    downloadPreferences.downloadOnlyOverWifi().changes(),
                ) { state, requireWifi -> if (owner.holds()) checkNetworkState(state, requireWifi) }
                    .launchIn(this)

                while (!isStopped && owner.holds() && downloadManager.isRunning) {
                    delay(1.seconds)
                }
                networkWatcher.cancel()
            }
        } catch (e: Exception) {
            if (e !is CancellationException && owner.holds() && downloadManager.isRunning) {
                downloadManager.pauseDownloads()
            }
            throw e
        } finally {
            if (stoppedBySystem() && owner.holds() && downloadManager.isRunning) {
                if (stoppedByUser()) downloadManager.pauseDownloads() else downloadManager.interruptDownloads()
            }
        }

        return Result.success()
    }

    @SuppressLint("NewApi")
    private fun stoppedBySystem() = isStopped && stopReason != WorkInfo.STOP_REASON_CANCELLED_BY_APP

    /** The user stopped the app's work in the system's list of active apps, so it must not come back by itself. */
    @SuppressLint("NewApi")
    private fun stoppedByUser() = stopReason == WorkInfo.STOP_REASON_USER

    private fun checkNetworkState(state: NetworkState, requireWifi: Boolean): Boolean {
        return if (state.isOnline) {
            val noWifi = requireWifi && !state.isWifi
            if (noWifi) {
                downloadManager.downloaderStop(
                    applicationContext.getString(R.string.download_notifier_text_only_wifi),
                )
            }
            !noWifi
        } else {
            downloadManager.downloaderStop(applicationContext.getString(R.string.download_notifier_no_network))
            false
        }
    }

    companion object {
        private const val TAG = "Downloader"

        // Tsuzuki -->
        /** @param transfer whether a reader waits for a long queue, which runs as a [DownloadTransferJob] if it can. */
        fun start(context: Context, transfer: Boolean = false) {
            if (transfer && DownloadTransferJob.schedule(context)) return
            if (DownloadTransferJob.comesBack(context)) return
            DownloadTransferJob.cancel(context)
            // Tsuzuki <--
            val request = OneTimeWorkRequestBuilder<DownloadJob>()
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }

        // Tsuzuki -->
        /** Turns the running worker into a transfer. The worker goes on when that can't be. */
        fun protect(context: Context) {
            if (!DownloadOwner.isTransfer) DownloadTransferJob.schedule(context)
        }

        fun stop(context: Context) {
            DownloadTransferJob.cancel(context)
            stopWorker(context)
        }
        // Tsuzuki <--

        internal fun stopWorker(context: Context) {
            WorkManager.getInstance(context)
                .cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context): Boolean {
            // Tsuzuki: either kind
            if (DownloadOwner.isTransfer) return true
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(TAG)
                .get()
                .let { list -> list.count { it.state == WorkInfo.State.RUNNING } == 1 }
        }

        fun isRunningFlow(context: Context): Flow<Boolean> {
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWorkLiveData(TAG)
                .asFlow()
                .map { list -> list.count { it.state == WorkInfo.State.RUNNING } == 1 }
                .combine(DownloadOwner.isTransferFlow) { worker, transfer -> worker || transfer }
        }
    }
}
