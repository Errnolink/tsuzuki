package eu.kanade.tachiyomi.data.download

import android.app.Application
import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PersistableBundle
import androidx.work.WorkManager
import dev.errnolink.tsuzuki.data.download.DownloadOwner
import dev.errnolink.tsuzuki.data.download.DownloadTransferJob
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** What is asked of the system on both sides of Android 14. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 36], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DownloadTransferJobTest {
    private val online = NetworkState(isConnected = true, isValidated = true, isWifi = false)
    private val network = MutableStateFlow(online)
    private val wifiOnly = TestPreference(false)
    private val isNew = Build.VERSION.SDK_INT >= 34

    /** The jobs the system holds. */
    private val jobs = mutableMapOf<Int, JobInfo>()
    private var allowed = true
    private var answer = JobScheduler.RESULT_SUCCESS
    private val scheduler = mockk<JobScheduler> {
        if (isNew) every { canRunUserInitiatedJobs() } answers { allowed }
        every { schedule(any()) } answers {
            if (answer == JobScheduler.RESULT_SUCCESS) jobs[firstArg<JobInfo>().id] = firstArg()
            answer
        }
        every { getPendingJob(any()) } answers { jobs[firstArg()] }
        every { cancel(any()) } answers { jobs.remove(firstArg<Int>()); Unit }
    }
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getSystemService(name: String): Any? = if (name == JOB_SCHEDULER_SERVICE) scheduler else super.getSystemService(name)
        override fun getApplicationContext(): Context = this
    }
    private val workers = mockk<WorkManager>(relaxed = true)
    private val manager = mockk<DownloadManager>(relaxed = true)

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(mockk<DownloadPreferences> { every { downloadOnlyOverWifi() } returns wifiOnly })
        Injekt.addSingleton(manager)
        mockkStatic("eu.kanade.tachiyomi.util.system.NetworkStateTrackerKt")
        every { any<Context>().activeNetworkState() } answers { network.value }
        every { any<Context>().networkStateFlow() } returns network
        mockkObject(WorkManager.Companion)
        every { WorkManager.getInstance(any<Context>()) } returns workers
    }

    @After
    fun tearDown() {
        DownloadOwner.dropTransfer()
        unmockkAll()
        Injekt = InjektScope(DefaultRegistrar())
    }

    private fun workerStarts(times: Int) = verify(exactly = times) { workers.enqueueUniqueWork(any(), any(), any<androidx.work.OneTimeWorkRequest>()) }

    @Test
    fun `a long queue is a transfer since Android 14 and a worker before`() {
        DownloadJob.start(context, transfer = true)
        if (!isNew) {
            assertTrue(jobs.isEmpty())
            workerStarts(1)
            return
        }
        workerStarts(0)
        val job = jobs.values.single()
        assertTrue(job.isUserInitiated)
        assertTrue(job.isPersisted)
        assertTrue(job.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        assertFalse(job.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }

    @Test
    fun `everything else stays a worker`() {
        DownloadJob.start(context)
        assertTrue(jobs.isEmpty())
        workerStarts(1)
    }

    @Test
    fun `a system that says no leaves it to the worker`() {
        allowed = false
        DownloadJob.start(context, transfer = true)
        workerStarts(1)
        allowed = true
        answer = JobScheduler.RESULT_FAILURE
        DownloadJob.start(context, transfer = true)
        workerStarts(2)
        every { scheduler.schedule(any()) } throws IllegalArgumentException("no such service")
        DownloadJob.start(context, transfer = true)
        workerStarts(3)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun `Wi-Fi only is part of the job`() {
        if (!isNew) return
        wifiOnly.set(true)
        network.value = online.copy(isWifi = true)
        DownloadJob.start(context, transfer = true)
        assertTrue(jobs.values.single().requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))

        // Without that setting the job would wait for nothing
        wifiOnly.set(false)
        DownloadJob.start(context)
        assertTrue(jobs.isEmpty())
        workerStarts(1)
    }

    @Test
    fun `without network a transfer that waits is kept, and otherwise the worker says why`() {
        if (!isNew) return
        network.value = online.copy(isConnected = false)
        DownloadJob.start(context, transfer = true)
        workerStarts(1)

        network.value = online
        DownloadJob.start(context, transfer = true)
        network.value = online.copy(isConnected = false)
        DownloadJob.start(context, transfer = true)
        DownloadJob.start(context)
        workerStarts(1)
        assertEquals(1, jobs.size)
    }

    @Test
    fun `stop ends both kinds`() {
        DownloadJob.start(context, transfer = true)
        DownloadJob.stop(context)
        assertTrue(jobs.isEmpty())
        verify { workers.cancelUniqueWork("Downloader") }
    }

    @Test
    fun `the manifest has the service and the permission`() {
        val app = RuntimeEnvironment.getApplication()
        val service = app.packageManager.getServiceInfo(ComponentName(app, "dev.errnolink.tsuzuki.data.download.DownloadTransferJob"), 0)
        assertEquals("android.permission.BIND_JOB_SERVICE", service.permission)
        assertFalse(service.exported)
        val permissions = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!
        assertTrue("android.permission.RUN_USER_INITIATED_JOBS" in permissions)
        assertTrue("android.permission.RECEIVE_BOOT_COMPLETED" in permissions)
    }

    @Test
    fun `the service runs the queue, ends the worker and stops when the system says so`() {
        if (!isNew) return
        mockkObject(DownloadJob.Companion)
        every { DownloadJob.stopWorker(any()) } just runs
        var running = false
        coEvery { manager.awaitRestored() } just runs
        every { manager.isPausedByReader } returns false
        every { manager.isRunning } answers { running }
        every { manager.downloaderStart() } answers { running = true; true }
        every { manager.interruptDownloads() } answers { running = false }
        every { manager.progressNotification() } returns Notification()
        val params = mockk<JobParameters>(relaxed = true) {
            every { extras } returns PersistableBundle()
            every { stopReason } returns JobParameters.STOP_REASON_DEVICE_STATE
        }
        val service = Robolectric.buildService(DownloadTransferJob::class.java).create().get()
        service.onBind(null)

        assertTrue(service.onStartJob(params))
        assertTrue(DownloadOwner.isTransfer)
        verify { DownloadJob.stopWorker(any()) }
        val end = System.currentTimeMillis() + 5_000
        while (!running && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(running)

        assertTrue(service.onStopJob(params))
        assertFalse(running)
        assertFalse(DownloadOwner.isTransfer)
    }
}
