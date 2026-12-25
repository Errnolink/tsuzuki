package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.model.Download
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** One source pauses, the others run on, and the pause is still there after a restart. */
class DownloaderPauseSourceTest : DownloaderFixture() {
    @Test
    fun `a paused source stops and the others run on`() {
        val downloader = downloader()
        downloader.queue(10, 11, 20, 21)
        assertTrue(downloader.start())
        wait("both run side by side") { "+10" in events && "+20" in events }

        downloader.pauseSource(1)
        wait("the first is stopped") { "-10" in events }
        Thread.sleep(150)
        assertEquals(setOf("+10", "+20", "-10"), events.toSet())
        assertTrue(downloader.isRunning)
        assertEquals(Download.State.QUEUE, downloader.status(10))
        assertEquals(listOf(10L, 11L, 20L, 21L), downloader.queueState.value.map { it.chapter.id })

        downloader.resumeSource(1)
        wait("it goes on") { events.count { it == "+10" } == 2 }
        assertEquals(1, events.count { it == "+20" })
    }

    @Test
    fun `a source never serves its old and its new job at once`() {
        val downloader = downloader()
        downloader.queue(10, 20)
        downloader.start()
        wait("both run") { "+10" in events && "+20" in events }
        repeat(4) {
            downloader.pauseSource(1)
            Thread.sleep(15)
            downloader.resumeSource(1)
            Thread.sleep(15)
        }
        Thread.sleep(400)
        var open = 0
        events.filter { it.endsWith("10") }.forEach {
            open += if (it.startsWith("+")) 1 else -1
            assertTrue(open <= 1, "$events")
        }
        assertEquals(1, open, "$events")
    }

    @Test
    fun `the downloader stops when only paused sources are left`() {
        val downloader = downloader()
        downloader.queue(10, 11)
        downloader.start()
        wait("it runs") { "+10" in events }
        downloader.pauseSource(1)
        wait("nothing runs") { !downloader.isRunning && "-10" in events }
        assertTrue(downloader.queueState.value.all { it.status == Download.State.QUEUE })
        assertFalse(downloader.start())
        verify { DownloadJob.stop(any()) }
    }

    @Test
    fun `the pause and the order are there after a restart`() {
        val before = downloader()
        before.queue(10, 11, 20, 21)
        before.updateQueue { queue -> listOf(11L, 10L, 21L, 20L).map { id -> queue.first { it.chapter.id == id } } }
        before.pauseSource(1)

        val after = downloader()
        wait("the queue is back") { after.queueState.value.size == 4 }
        assertEquals(listOf(11L, 10L, 21L, 20L), after.queueState.value.map { it.chapter.id })
        assertTrue(after.start())
        wait("the other source starts") { "+21" in events }
        Thread.sleep(150)
        assertEquals(listOf("+21"), events.toList())
    }

    @Test
    fun `resuming one source of a queue that stands still starts only that one`() {
        val downloader = downloader()
        downloader.queue(10, 20)
        downloader.resumeSource(2)
        assertTrue(downloader.start())
        wait("it starts") { "+20" in events }
        Thread.sleep(100)
        assertEquals(listOf("+20"), events.toList())
        downloader.pause()
        downloader.stop()
        downloader.resumeSourcesIfAllPaused()
        assertEquals(setOf("1"), paused.get(), "one of the two may start, so the pause of the other stays")
    }

    @Test
    fun `a retry leaves the other downloads alone`() {
        failing += "10"
        val downloader = downloader()
        downloader.queue(10, 20)
        downloader.start()
        wait("one fails") { downloader.status(10) == Download.State.ERROR && "+20" in events }
        failing.clear()
        downloader.retry(downloader.queueState.value.first { it.chapter.id == 10L })
        wait("it runs again") { events.count { it == "+10" } == 2 }
        assertEquals(1, events.count { it == "+20" })
    }

    @Test
    fun `new chapters of another source start while the queue holds only paused ones`() {
        val downloader = downloader()
        downloader.queue(10)
        downloader.pauseSource(1)
        runBlocking { downloader.queueChapters(manga(2), listOf(chapter(20)), autoStart = true) }
        verify(exactly = 1) { DownloadJob.start(any(), any()) }
        assertEquals(setOf("1"), paused.get())
    }

    @Test
    fun `a pause ends with the last download of its source`() {
        val downloader = downloader()
        downloader.queue(10)
        downloader.pauseSource(1)
        downloader.removeFromQueueAndRestart(listOf(chapter(10)))
        assertEquals(setOf("1"), paused.get(), "an undo still finds it")
        downloader.queue(11)
        assertEquals(emptySet<String>(), paused.get())
    }
}
