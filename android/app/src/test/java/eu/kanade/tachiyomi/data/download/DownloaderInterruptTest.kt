package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.model.Download
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The system ends the download job, and WorkManager starts it again later. */
class DownloaderInterruptTest : DownloaderFixture() {

    @Test
    fun `the queue waits for the job to return and then goes on`() {
        val manager = manager()
        val downloader = downloaders.last()
        downloader.queue(10, 11)
        manager.downloaderStart()
        wait("the first chapter downloads") { "+10" in events }

        manager.interruptDownloads()

        assertFalse(manager.isRunning)
        assertEquals(listOf(10L, 11L), downloader.queueState.value.map { it.chapter.id })
        assertTrue(downloader.queueState.value.none { it.status == Download.State.ERROR })
        // Stopping the job here would call off the start WorkManager has planned
        verify(exactly = 0) { DownloadJob.stop(any()) }

        events.clear()
        assertTrue(manager.downloaderStart())
        wait("the first chapter downloads again") { "+10" in events }
    }

    @Test
    fun `a pause from the app calls the job off`() {
        val manager = manager()
        downloaders.last().queue(10)
        manager.downloaderStart()
        wait("the chapter downloads") { "+10" in events }

        manager.pauseDownloads()

        assertFalse(manager.isRunning)
        verify(atLeast = 1) { DownloadJob.stop(any()) }
    }
}
