package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.model.Download
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Reordering and canceling restart the downloader while a chapter may be busy with the storage, which can't be stopped. */
class DownloaderRestartTest : DownloaderFixture() {
    private val busy = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val opened = AtomicInteger()

    /** The first chapter hangs in the storage, and fails once it is let go. */
    private fun hangOnce() {
        mangaDir = {
            if (opened.incrementAndGet() == 1) {
                busy.countDown()
                release.await()
                Result.failure(IOException("storage"))
            } else {
                Result.success(mockk(relaxed = true))
            }
        }
    }

    private fun Downloader.assertGoesOn() {
        release.countDown()
        wait("the first chapter downloads") { "+10" in events }
        Thread.sleep(150)
        assertTrue(isRunning)
        assertTrue(queueState.value.none { it.status == Download.State.ERROR })
        verify(exactly = 0) { DownloadJob.stop(any()) }
    }

    @Test
    fun `a reorder keeps the foreground job although the old download fails late`() {
        hangOnce()
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        busy.await()
        downloader.updateQueue { it.toList() }
        downloader.assertGoesOn()
    }

    @Test
    fun `a cancel keeps the foreground job although the old download fails late`() {
        hangOnce()
        val downloader = downloader()
        downloader.queue(10, 11)
        downloader.start()
        busy.await()
        downloader.removeFromQueueAndRestart(listOf(chapter(11)))
        downloader.assertGoesOn()
    }

    @Test
    fun `a paused download that fails late waits instead of being marked as failed`() {
        hangOnce()
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        busy.await()
        downloader.pause()
        downloader.stop()
        release.countDown()
        Thread.sleep(150)
        assertEquals(Download.State.QUEUE, downloader.status(10))
    }

    @Test
    fun `the downloader stops after its last chapter failed`() {
        failing += "10"
        onError = { Thread.sleep(200) } // the job of its source ends in the meantime
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        wait("it stops") { !downloader.isRunning }
        assertEquals(Download.State.ERROR, downloader.status(10))
        verify { DownloadJob.stop(any()) }
    }

    @Test
    fun `renaming the only title that downloads stops the downloader`() {
        val manager = manager()
        val sourceManager = Injekt.getInstance<SourceManager>(SourceManager::class.java)
        every { sourceManager.getOrStub(any()) } returns sources[0]
        val folder = mockk<UniFile> {
            every { name } returns "Manga 1"
            every { renameTo(any()) } returns true
        }
        every { provider.findMangaDir(any(), any()) } returns folder
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(10)), autoStart = false) }
        manager.downloaderStart()
        wait("it runs") { "+10" in events }

        runBlocking { manager.renameManga(manga(1), "Other name") }
        verify { folder.renameTo("Other name") }
        wait("it stops") { !manager.isRunning }
        verify { DownloadJob.stop(any()) }
    }

    @Test
    fun `play brings the foreground job back when only the downloader runs`() {
        val manager = manager()
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(10)), autoStart = false) }
        manager.downloaderStart()
        wait("it runs") { "+10" in events }

        manager.resumeDownloads()
        verify(exactly = 0) { DownloadJob.start(any(), any()) }
        every { DownloadJob.isRunning(any()) } returns false
        manager.resumeDownloads()
        verify(exactly = 1) { DownloadJob.start(any(), any()) }
        assertEquals(1, events.count { it == "+10" })
    }
}
