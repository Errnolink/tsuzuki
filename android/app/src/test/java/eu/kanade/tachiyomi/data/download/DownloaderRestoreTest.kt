package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.model.Download
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The queue after a start of the app, whose sources load late, never, or months later. */
class DownloaderRestoreTest : DownloaderFixture() {
    private fun Downloader.ids() = queueState.value.map { it.chapter.id }

    /** The app closes with these downloads queued, in this order. */
    private fun leaveBehind(vararg ids: Long) {
        val before = downloader()
        before.queue(*ids)
        before.updateQueue { queue -> ids.map { id -> queue.first { it.chapter.id == id } } }
        assertEquals(ids.toSet(), stored.keys.mapTo(HashSet()) { it.toLong() })
    }

    @Test
    fun `downloads come back when the sources load after the app started, in their order`() {
        leaveBehind(20, 10, 21, 11)
        loaded.value = emptyList()
        val downloader = downloader()
        Thread.sleep(100)
        assertEquals(emptyList<Long>(), downloader.ids())
        assertEquals(4, stored.size)

        loaded.value = sources.take(1)
        wait("the first source's are back") { downloader.queueState.value.size == 2 }
        assertEquals(listOf(10L, 11L), downloader.ids())
        assertEquals(4, stored.size)

        loaded.value = sources
        wait("all are back") { downloader.queueState.value.size == 4 }
        assertEquals(listOf(20L, 10L, 21L, 11L), downloader.ids())
        assertTrue(downloader.queueState.value.all { it.status == Download.State.QUEUE })
    }

    @Test
    fun `a download without its source outlives starts, new downloads and a reorder, and keeps its place`() {
        leaveBehind(10, 20, 11)
        loaded.value = sources.take(1)
        val without = downloader()
        wait("the others are back") { without.queueState.value.size == 2 }
        without.queue(12)
        without.updateQueue { queue -> listOf(12L, 11L, 10L).map { id -> queue.first { it.chapter.id == id } } }
        without.removeFromQueueAndRestart(listOf(chapter(11)))
        assertEquals(setOf("10", "12", "20"), stored.keys)

        loaded.value = sources
        wait("it is back") { without.queueState.value.size == 3 }
        assertEquals(listOf(12L, 20L, 10L), without.ids())
        val later = downloader()
        wait("it is there after a start") { later.queueState.value.size == 3 }
        assertEquals(listOf(12L, 20L, 10L), later.ids())
    }

    @Test
    fun `canceling the last visible download keeps the one that waits for its source`() {
        leaveBehind(10, 20)
        loaded.value = sources.take(1)
        val downloader = downloader()
        wait("one is back") { downloader.queueState.value.size == 1 }
        downloader.updateQueue { emptyList() }
        assertEquals(setOf("20"), stored.keys)
    }

    @Test
    fun `clearing the queue or deleting a title also drops what waits`() {
        leaveBehind(10, 20, 21)
        loaded.value = sources.take(1)
        val downloader = downloader()
        wait("one is back") { downloader.queueState.value.size == 1 }
        downloader.removeFromQueueAndRestart(listOf(chapter(21)))
        assertEquals(setOf("10", "20"), stored.keys)
        downloader.clearQueue()
        assertTrue(stored.isEmpty())
    }

    @Test
    fun `downloads whose chapter or manga is gone are dropped`() {
        leaveBehind(10, 11, 20)
        goneMangas += 2
        goneChapters += 11
        val downloader = downloader()
        wait("one is back") { downloader.queueState.value.size == 1 }
        assertEquals(listOf(10L), downloader.ids())
        assertEquals(setOf("10"), stored.keys)
    }

    @Test
    fun `the download job waits for the queue`() = runBlocking {
        leaveBehind(20)
        loaded.value = emptyList()
        val downloader = downloader()
        Thread {
            Thread.sleep(200)
            loaded.value = sources
        }.start()
        downloader.awaitRestored()
        assertTrue(downloader.start())
    }
}
