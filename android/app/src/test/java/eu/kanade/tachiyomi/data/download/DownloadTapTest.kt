package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.widget.Toast
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.util.system.toast
import exh.source.MERGED_SOURCE_ID
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A reader taps Download while the queue stands still. */
class DownloadTapTest : DownloaderFixture() {
    private var toasts = 0

    @BeforeEach
    fun countToasts() {
        mockkStatic("eu.kanade.tachiyomi.util.system.ToastExtensionsKt")
        every { any<Context>().toast(any<String>(), any(), any()) } answers {
            toasts++
            mockk<Toast>()
        }
    }

    private fun DownloadManager.tap(id: Long) = runBlocking { downloadChapters(manga(id / 10), listOf(chapter(id))) }
    private fun DownloadManager.leaveQueued(id: Long) =
        runBlocking { downloadChapters(manga(id / 10), listOf(chapter(id)), autoStart = false) }
    private fun DownloadManager.status(id: Long) = queueState.value.first { it.chapter.id == id }.status
    private fun started(times: Int) = verify(exactly = times) { DownloadJob.start(any(), any()) }
    private fun forgetStarts() = clearMocks(DownloadJob, answers = false)

    @Test
    fun `it starts a queue that is stopped`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.tap(20)
        started(1)
        assertEquals(0, toasts)
    }

    @Test
    fun `it starts a queue that came back with the app`() {
        manager().leaveQueued(10)
        val manager = manager()
        wait("the queue is back") { manager.queueState.value.size == 1 }
        manager.tap(20)
        started(1)
    }

    @Test
    fun `it starts a queue that stopped because everything failed`() {
        failing += "10"
        val manager = manager()
        manager.leaveQueued(10)
        manager.downloaderStart()
        wait("it failed") { !manager.isRunning && manager.status(10) == Download.State.ERROR }
        failing.clear()
        manager.tap(20)
        started(1)
    }

    @Test
    fun `it tries a failed chapter again`() {
        failing += "10"
        val manager = manager()
        manager.leaveQueued(10)
        manager.downloaderStart()
        wait("it failed") { !manager.isRunning && manager.status(10) == Download.State.ERROR }
        failing.clear()
        manager.tap(10)
        started(1)
        assertEquals(Download.State.QUEUE, manager.status(10))
    }

    @Test
    fun `it leaves a running queue alone`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.downloaderStart()
        manager.tap(20)
        started(0)
        wait("both run") { "+10" in events && "+20" in events }
    }

    @Test
    fun `a queue the reader paused stays paused and says so, also after a restart`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.pauseDownloadsByReader()
        manager.tap(11)
        assertEquals(1, toasts)
        manager.startDownloads() // a library update that found chapters
        started(0)

        val later = manager()
        wait("the queue is back") { later.queueState.value.size == 2 }
        later.tap(20)
        started(0)
        assertEquals(2, toasts)

        later.resumeDownloads()
        started(1)
        forgetStarts()
        later.leaveQueued(21)
        later.tap(12)
        started(1)
        assertEquals(2, toasts)
    }

    @Test
    fun `a source the reader paused says so`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.pauseSource(1)
        manager.tap(11)
        assertEquals(1, toasts)
        manager.tap(20)
        started(1)
        assertEquals(1, toasts)
    }

    @Test
    fun `chapters the app queues by itself say nothing`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.pauseDownloadsByReader()
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(11)), asked = false) }
        assertEquals(0, toasts)
        assertEquals(2, manager.queueState.value.size)
    }

    @Test
    fun `the pause ends with the last download`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.pauseDownloadsByReader()
        manager.clearQueue()
        manager.tap(20)
        started(1)
        assertEquals(0, toasts)
    }

    @Test
    fun `chapters of a merged title download from the source they belong to`() {
        val manager = manager()
        val merged = manga(1).copy(id = 99, source = MERGED_SOURCE_ID)
        runBlocking { manager.downloadChapters(merged, listOf(chapter(10), chapter(21), chapter(11))) }
        assertEquals(
            listOf(10L to 1L, 11L to 1L, 21L to 2L),
            manager.queueState.value.map { it.chapter.id to it.source.id }.sortedBy { it.first },
        )
        started(2)
    }

    @Test
    fun `a merged title on a paused queue says so once`() {
        val manager = manager()
        manager.leaveQueued(10)
        manager.pauseDownloadsByReader()
        val merged = manga(1).copy(id = 99, source = MERGED_SOURCE_ID)
        runBlocking { manager.downloadChapters(merged, listOf(chapter(11), chapter(21))) }
        assertEquals(1, toasts)
        assertEquals(3, manager.queueState.value.size)
    }
}
