package dev.errnolink.tsuzuki.data.download

import android.annotation.SuppressLint
import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

/**
 * Runs a long queue that a reader started, as the transfer Android 14 has for that. The system gives it no time limit
 * and starts it again by itself, so it goes on after the network was gone or the app was closed for memory.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class DownloadTransferJob : JobService() {

    private val downloadManager: DownloadManager by injectLazy()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var transfer: DownloadTransfer? = null
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        // The system ends the app when this takes long
        showProgress(params)
        val transfer = DownloadTransfer(
            downloadManager,
            network = networkStateFlow().onStart { emit(activeNetworkState()) },
            wifiOnly = Injekt.get<DownloadPreferences>().downloadOnlyOverWifi().changes(),
            startsOnWifi = params.extras.getBoolean(KEY_WIFI),
            offline = getString(R.string.download_notifier_no_network),
            noWifi = getString(R.string.download_notifier_text_only_wifi),
            showProgress = { showProgress(params) },
            showWaiting = {
                // Stays when the job ends, and goes when the downloads do
                setNotification(params, Notifications.ID_DOWNLOAD_CHAPTER_PAUSED, it, JOB_END_NOTIFICATION_POLICY_DETACH)
            },
        ).also { this.transfer = it }
        transfer.take()
        // The worker that ran until now sees that it lost the queue, and the downloads don't notice
        DownloadJob.stopWorker(applicationContext)
        work = scope.launch {
            val again = transfer.run()
            jobFinished(params, again)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return transfer?.stopped(params.stopReason) ?: false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun showProgress(params: JobParameters) = setNotification(
        params,
        Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS,
        downloadManager.progressNotification(),
        JOB_END_NOTIFICATION_POLICY_REMOVE,
    )

    companion object {
        // WorkManager counts its own jobs up from 0
        internal const val ID = -201
        internal const val KEY_WIFI = "wifi"

        @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun isKnown() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        private fun wifiOnly() = Injekt.get<DownloadPreferences>().downloadOnlyOverWifi().get()

        private fun canRun(context: Context, wifiOnly: Boolean) =
            context.activeNetworkState().let { it.isOnline && (it.isWifi || !wifiOnly) }

        /**
         * Asks the system to run the queue as a transfer. It says no when the app may not have such jobs or isn't on
         * screen. Without network it isn't asked, since the reader then hears at once why nothing downloads.
         */
        // The permission comes with the manifest entry of this service, and the system is asked for both
        @SuppressLint("MissingPermission")
        fun schedule(context: Context): Boolean {
            if (!isKnown()) return false
            val wifiOnly = wifiOnly()
            if (!canRun(context, wifiOnly)) return false
            val scheduler = context.getSystemService<JobScheduler>() ?: return false
            return try {
                scheduler.canRunUserInitiatedJobs() && scheduler.schedule(info(context, wifiOnly)) == JobScheduler.RESULT_SUCCESS
            } catch (e: RuntimeException) {
                logcat(LogPriority.ERROR, e) { "No transfer job for the downloads" }
                false
            }
        }

        @SuppressLint("MissingPermission")
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun info(context: Context, wifiOnly: Boolean): JobInfo {
            val network = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .apply { if (wifiOnly) addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }
                .build()
            return JobInfo.Builder(ID, ComponentName(context, DownloadTransferJob::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .setExtras(PersistableBundle().apply { putBoolean(KEY_WIFI, wifiOnly) })
                // Also after the phone was off, as with WorkManager
                .setPersisted(true)
                .build()
        }

        /** Whether the system holds a transfer that goes on by itself, now or as soon as there is network. */
        fun comesBack(context: Context): Boolean {
            if (!isKnown()) return false
            val job = context.getSystemService<JobScheduler>()?.getPendingJob(ID) ?: return false
            val wifiOnly = wifiOnly()
            return job.extras.getBoolean(KEY_WIFI) == wifiOnly && (!DownloadOwner.isTransfer || !canRun(context, wifiOnly))
        }

        fun cancel(context: Context) {
            if (!isKnown()) return
            DownloadOwner.dropTransfer()
            context.getSystemService<JobScheduler>()?.cancel(ID)
        }
    }
}

/**
 * One run of the queue as a transfer.
 *
 * @param startsOnWifi whether the system waits for Wi-Fi before it starts the job again.
 */
internal class DownloadTransfer(
    private val downloadManager: DownloadManager,
    private val network: Flow<NetworkState>,
    private val wifiOnly: Flow<Boolean>,
    private val startsOnWifi: Boolean,
    private val offline: String,
    private val noWifi: String,
    private val showProgress: () -> Unit,
    private val showWaiting: (Notification) -> Unit,
    // A short gap needs no new job
    private val patience: Duration = 1.minutes,
) {
    private val owner = DownloadOwner(transfer = true)

    fun take() = owner.take()

    /** Downloads until nothing is left. True when the system should start the job again, once there is network. */
    suspend fun run(): Boolean = try {
        val again = download()
        owner.release() && again
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e)
        if (owner.release() && downloadManager.isRunning) downloadManager.pauseDownloads()
        false
    }

    private suspend fun download(): Boolean = coroutineScope {
        val watcher = Job()
        try {
            val states = combine(network, wifiOnly, ::Pair).stateIn(CoroutineScope(coroutineContext + watcher))
            downloadManager.awaitRestored()
            var running = false
            var waited = 0.seconds
            while (owner.holds()) {
                val state = states.value
                val (now, wifi) = state
                val missing = if (!now.isOnline) offline else noWifi.takeIf { wifi && !now.isWifi }
                when {
                    missing == null && !running -> {
                        // First this one, since the system keeps a notification that belongs to a job
                        showProgress()
                        if (downloadManager.isPausedByReader) return@coroutineScope false
                        if (!downloadManager.isRunning && !downloadManager.downloaderStart()) return@coroutineScope false
                        running = true
                        waited = 0.seconds
                    }
                    missing == null -> if (!downloadManager.isRunning) return@coroutineScope false
                    // The setting changed, and the system would start the job again without Wi-Fi
                    missing == noWifi && !startsOnWifi -> {
                        downloadManager.downloaderStop(missing)
                        return@coroutineScope false
                    }
                    running || waited == 0.seconds -> {
                        showWaiting(downloadManager.waitForNetwork(missing))
                        running = false
                        waited += TICK
                    }
                    waited > patience -> return@coroutineScope true
                    else -> waited += TICK
                }
                withTimeoutOrNull(TICK) { states.first { it != state } }
            }
            false
        } finally {
            watcher.cancel()
        }
    }

    /** The system ends the job. True when it should start it again. */
    fun stopped(reason: Int): Boolean {
        // Cancelled by the app: the downloads stopped, or another job took them over
        if (!owner.release() || reason == JobParameters.STOP_REASON_CANCELLED_BY_APP) return false
        if (reason == JobParameters.STOP_REASON_USER) {
            if (downloadManager.isRunning) downloadManager.pauseDownloads()
            return false
        }
        if (downloadManager.isRunning) {
            if (reason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY) {
                downloadManager.waitForNetwork(if (startsOnWifi) noWifi else offline)
            } else {
                downloadManager.interruptDownloads()
            }
        }
        return true
    }

    private companion object {
        val TICK = 1.seconds
    }
}
