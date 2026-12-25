package eu.kanade.tachiyomi.data.download

import android.app.job.JobParameters
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import dev.errnolink.tsuzuki.data.download.DownloadOwner
import dev.errnolink.tsuzuki.data.download.DownloadTransfer
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.verify
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

/** The real queue under the two kinds of job, one of which runs it at any time. */
class DownloadTransferTest : DownloaderFixture() {
    private val mobile = NetworkState(isConnected = true, isValidated = true, isWifi = false)
    private val gone = NetworkState(isConnected = false, isValidated = false, isWifi = false)
    private val network = MutableStateFlow(mobile)
    private val wifiOnly = TestPreference(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val waiting = mutableListOf<String>()

    @BeforeEach
    fun setUpJobs() {
        // As the real one: the system cancels the transfer
        every { DownloadJob.stop(any()) } answers { DownloadOwner.dropTransfer() }
        every { anyConstructed<DownloadNotifier>().onWaiting(any()) } answers { waiting += firstArg<String>(); mockk() }
        val preferences = Injekt.getInstance<DownloadPreferences>(DownloadPreferences::class.java)
        every { preferences.downloadOnlyOverWifi() } returns wifiOnly
        mockkStatic("eu.kanade.tachiyomi.util.system.NetworkStateTrackerKt", "eu.kanade.tachiyomi.util.system.WorkManagerExtensionsKt")
        every { any<Context>().activeNetworkState() } answers { network.value }
        every { any<Context>().networkStateFlow() } returns network
        coEvery { any<CoroutineWorker>().setForegroundSafely() } just runs
    }

    @AfterEach
    fun endJobs() {
        scope.cancel()
        DownloadOwner.dropTransfer()
    }

    private inner class Run(manager: DownloadManager, onWifi: Boolean = false, patience: Duration = 1.minutes) {
        val transfer = DownloadTransfer(manager, network, wifiOnly.changes(), onWifi, "offline", "no wifi", {}, {}, patience)
        val result: Deferred<Boolean>

        init {
            transfer.take()
            result = scope.async { transfer.run() }
        }

        /** Whether the system is to start the job again. */
        fun ends(): Boolean = runBlocking { withTimeout(10.seconds) { result.await() } }

        fun stop(reason: Int): Boolean {
            result.cancel()
            return transfer.stopped(reason)
        }
    }

    private fun worker(manager: DownloadManager): Pair<DownloadJob, Deferred<ListenableWorker.Result>> {
        Injekt.addSingleton(manager)
        val job = DownloadJob(context, mockk(relaxed = true))
        return job to scope.async { job.doWork() }
    }

    private fun Deferred<ListenableWorker.Result>.ends() = runBlocking { withTimeout(10.seconds) { await() } }

    private fun DownloadManager.leave(vararg ids: Long) =
        runBlocking { ids.groupBy { it / 10 }.forEach { (id, chapters) -> downloadChapters(manga(id), chapters.map(::chapter), autoStart = false) } }

    private fun DownloadManager.status(id: Long) = queueState.value.first { it.chapter.id == id }.status
    private fun begun(chapter: String) = events.count { it == "+$chapter" }
    private fun loads(chapter: String, times: Int = 1) = wait("chapter $chapter loads") { begun(chapter) == times }

    @Test
    fun `a pause ends it, and resume goes on with the same queue`() {
        val manager = manager().apply { leave(10, 11) }
        val first = Run(manager)
        loads("10")
        manager.pauseDownloadsByReader()
        assertFalse(first.ends())
        assertFalse(DownloadOwner.isTransfer)
        assertFalse(manager.isRunning)
        assertEquals(listOf(10L, 11L), manager.queueState.value.map { it.chapter.id })

        // One the system started all the same downloads nothing
        assertFalse(Run(manager).ends())
        assertEquals(1, begun("10"))

        manager.resumeDownloads()
        Run(manager)
        loads("10", times = 2)
    }

    @Test
    fun `cancel all ends it and leaves nothing for a restart`() {
        val manager = manager().apply { leave(10, 11) }
        val run = Run(manager)
        loads("10")
        manager.clearQueue()
        assertFalse(run.ends())
        assertTrue(stored.isEmpty())
        assertFalse(manager.isRunning)
    }

    @Test
    fun `it ends with the last chapter`() {
        failing += listOf("10", "11")
        val manager = manager().apply { leave(10, 11) }
        assertFalse(Run(manager).ends())
        assertEquals(Download.State.ERROR, manager.status(11))
        assertFalse(DownloadOwner.isTransfer)
    }

    @Test
    fun `a short time without network fails nothing and needs no new job`() {
        val manager = manager().apply { leave(10, 11) }
        val run = Run(manager)
        loads("10")
        network.value = gone
        wait("it waits") { waiting.isNotEmpty() && !manager.isRunning }
        assertEquals(Download.State.QUEUE, manager.status(10))
        network.value = mobile
        loads("10", times = 2)
        assertEquals(listOf("offline"), waiting)
        assertTrue(errors.isEmpty())
        assertTrue(run.result.isActive)
    }

    @Test
    fun `without network for long it asks for a new job`() {
        val manager = manager().apply { leave(10, 11) }
        val run = Run(manager, patience = 1.seconds)
        loads("10")
        network.value = gone
        assertTrue(run.ends())
        assertEquals(Download.State.QUEUE, manager.status(10))
        assertEquals(2, stored.size)

        network.value = mobile
        Run(manager)
        loads("10", times = 2)
    }

    @Test
    fun `the system ends it for the network and starts it again`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        assertTrue(run.stop(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals(listOf("offline"), waiting)
        assertEquals(Download.State.QUEUE, manager.status(10))
        Run(manager)
        loads("10", times = 2)
    }

    @Test
    fun `the system ends it for another reason and starts it again`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        assertTrue(run.stop(JobParameters.STOP_REASON_DEVICE_STATE))
        assertTrue(waiting.isEmpty())
        assertFalse(manager.isRunning)
        assertEquals(Download.State.QUEUE, manager.status(10))
    }

    @Test
    fun `a user who stops the app's work pauses the downloads`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        assertFalse(run.stop(JobParameters.STOP_REASON_USER))
        assertFalse(manager.isRunning)
        assertEquals(1, stored.size)
    }

    @Test
    fun `Wi-Fi only waits for Wi-Fi when the job does`() {
        network.value = mobile.copy(isWifi = true)
        wifiOnly.set(true)
        val manager = manager().apply { leave(10) }
        val run = Run(manager, onWifi = true, patience = 1.seconds)
        loads("10")
        network.value = mobile
        assertTrue(run.ends())
        assertEquals(listOf("no wifi"), waiting)
    }

    @Test
    fun `Wi-Fi only switched on later stops a job that doesn't wait for it`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        wifiOnly.set(true)
        assertFalse(run.ends())
        verify { anyConstructed<DownloadNotifier>().onWarning("no wifi", any(), any(), any()) }
        assertFalse(manager.isRunning)
    }

    @Test
    fun `a killed app goes on with the stored queue`() {
        manager().let { before ->
            before.leave(10, 11, 20)
            Run(before)
            loads("10")
            loads("20")
            // The process is gone: nothing of it reports back
            before.interruptDownloads()
            DownloadOwner.dropTransfer()
        }
        val after = manager()
        Run(after)
        loads("10", times = 2)
        loads("20", times = 2)
        assertEquals(listOf(10L, 11L, 20L), after.queueState.value.map { it.chapter.id })
    }

    @Test
    fun `a transfer takes over from the worker and the chapter doesn't notice`() {
        val manager = manager().apply { leave(10) }
        val (job, work) = worker(manager)
        loads("10")
        val run = Run(manager)
        assertEquals(ListenableWorker.Result.success(), work.ends())

        // The system had its own reasons to end the worker at the same time
        job.stop(WorkInfo.STOP_REASON_QUOTA)
        Thread.sleep(200)
        assertTrue(run.result.isActive)
        assertTrue(manager.isRunning)
        assertEquals(listOf("+10"), events.toList())
    }

    @Test
    fun `a worker that is stopped after the change leaves the downloads alone`() {
        val manager = manager().apply { leave(10) }
        val (job, work) = worker(manager)
        loads("10")
        val run = Run(manager)
        job.stop(WorkInfo.STOP_REASON_QUOTA)
        work.cancel()
        runBlocking { work.join() }
        Thread.sleep(200)
        assertTrue(manager.isRunning)
        assertTrue(run.result.isActive)
        assertEquals(listOf("+10"), events.toList())
    }

    @Test
    fun `the worker takes over from a transfer and the chapter doesn't notice`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        DownloadOwner.dropTransfer()
        val (_, work) = worker(manager)
        assertFalse(run.ends())
        // The system's cancel arrives late
        assertFalse(run.stop(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        Thread.sleep(200)
        assertTrue(work.isActive)
        assertTrue(manager.isRunning)
        assertEquals(listOf("+10"), events.toList())
    }

    @Test
    fun `a worker that starts beside a transfer ends at once`() {
        val manager = manager().apply { leave(10) }
        val run = Run(manager)
        loads("10")
        val (_, work) = worker(manager)
        assertEquals(ListenableWorker.Result.success(), work.ends())
        assertTrue(run.result.isActive)
        assertTrue(DownloadOwner.isTransfer)
        assertEquals(listOf("+10"), events.toList())
    }

    @Test
    fun `only a long queue a reader started asks for a transfer`() {
        every { DownloadJob.isRunning(any()) } returns false
        val chapters = List(5) { chapter(10L + it) }
        runBlocking { manager().downloadChapters(manga(1), chapters.take(4)) }
        verify(exactly = 1) { DownloadJob.start(any(), false) }
        stored.clear()
        runBlocking { manager().downloadChapters(manga(1), chapters) }
        verify(exactly = 1) { DownloadJob.start(any(), true) }
        stored.clear()

        // After a library update, and by itself while reading
        manager().apply { leave(10, 11, 12, 13, 14) }.startDownloads()
        verify(exactly = 2) { DownloadJob.start(any(), false) }
        stored.clear()
        runBlocking { manager().downloadChapters(manga(1), chapters, asked = false) }
        verify(exactly = 3) { DownloadJob.start(any(), false) }
        stored.clear()

        // From the notification
        manager().apply { leave(10, 11, 12, 13, 14) }.resumeDownloads(onScreen = false)
        verify(exactly = 4) { DownloadJob.start(any(), false) }
        verify(exactly = 1) { DownloadJob.start(any(), true) }
    }

    @Test
    fun `a running queue that grows long is protected once a reader adds to it`() {
        val manager = manager().apply { leave(10, 11, 12) }
        manager.downloaderStart()
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(13))) }
        verify(exactly = 0) { DownloadJob.protect(any()) }
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(14)), asked = false) }
        verify(exactly = 0) { DownloadJob.protect(any()) }
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(15))) }
        verify(exactly = 1) { DownloadJob.protect(any()) }
        verify(exactly = 0) { DownloadJob.start(any(), any()) }
    }
}
