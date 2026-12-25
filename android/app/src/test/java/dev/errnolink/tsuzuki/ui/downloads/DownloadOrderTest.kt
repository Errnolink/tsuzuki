package dev.errnolink.tsuzuki.ui.downloads

import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class DownloadOrderTest {
    private val sources = listOf(1L, 2L).associateWith { id -> mockk<HttpSource> { every { this@mockk.id } returns id } }
    private fun download(id: Long) = Download(sources.getValue(id / 10), Manga.create().copy(id = id / 10), Chapter.create().copy(id = id))
    private val queue = listOf(10L, 11L, 12L, 20L, 21L).map(::download)
    private val List<Download>.ids get() = map { it.chapter.id }

    @Test
    fun `the order of one source leaves the other alone`() {
        assertEquals(listOf(12L, 10L, 11L, 20L, 21L), queue.inOrder(1, listOf(12, 10, 11)).ids)
        assertEquals(listOf(12L, 20L, 10L), listOf(10L, 20L, 12L).map(::download).inOrder(1, listOf(12, 10)).ids)
    }

    @Test
    fun `a chapter that came in the meantime goes last, one that left is no trouble`() {
        assertEquals(listOf(12L, 10L, 11L, 20L, 21L), queue.inOrder(1, listOf(99, 12, 10)).ids)
    }

    @Test
    fun `undo puts every chapter back in its place`() {
        for (gone in queue.indices) assertEquals(queue.ids, (queue - queue[gone]).withRestored(listOf(queue[gone]), queue.ids)?.ids)
        assertEquals(queue.ids, listOf(queue[1], queue[3]).withRestored(listOf(queue[0], queue[2], queue[4]), queue.ids)?.ids)
        assertEquals(queue.ids, emptyList<Download>().withRestored(queue, queue.ids)?.ids)
    }

    @Test
    fun `undo works after the next chapters have finished and does nothing twice`() {
        assertEquals(listOf(10L, 21L), listOf(queue[4]).withRestored(listOf(queue[0]), queue.ids)?.ids)
        assertNull(queue.withRestored(listOf(queue[0]), queue.ids))
    }

    @Test
    fun `one undo brings back everything cancelled one by one, in the old order`() {
        for (order in listOf(listOf(0, 1, 2), listOf(2, 1, 0), listOf(4, 0, 3), listOf(1, 4, 2))) {
            var live = queue
            var gone: CancelledDownloads? = null
            for (place in order) {
                val one = listOf(queue[place])
                gone = gone?.and(one, live.ids, running = false) ?: CancelledDownloads(one, live.ids, wasRunning = true)
                live = live - queue[place]
            }
            assertEquals(3, gone!!.downloads.size)
            assertEquals(queue.ids, gone.restoredTo(live)?.ids, "cancelled in the order $order")
            assertTrue(gone.wasRunning, "the run it ended goes on")
        }
    }

    @Test
    fun `a second cancel before the page has caught up counts once`() {
        val gone = CancelledDownloads(listOf(queue[0]), queue.ids, true).and(listOf(queue[0], queue[1]), queue.ids, true)
        assertEquals(2, gone.downloads.size)
        assertEquals(queue.ids, gone.restoredTo(queue.drop(2))?.ids)
    }

    @Test
    fun `an order changed between two cancels is kept`() {
        val moved = listOf(12L, 11L, 20L, 21L)
        val gone = CancelledDownloads(listOf(queue[0]), queue.ids, true).and(listOf(queue[3]), moved, true)
        assertEquals(listOf(12L, 10L, 11L, 20L, 21L), gone.restoredTo(listOf(12L, 11L, 21L).map(::download))?.ids)
    }

    @Test
    fun `up and down stay inside the source`() {
        assertEquals(listOf(11L, 10L, 12L, 20L, 21L), queue.moveBy(queue[0], 1).ids)
        assertEquals(queue.ids, queue.moveBy(queue[2], 1).ids)
        assertEquals(queue.ids, queue.moveBy(queue[3], -1).ids)
    }
}
