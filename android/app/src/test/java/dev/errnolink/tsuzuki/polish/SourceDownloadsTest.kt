package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The queue of Blend: what a finger or a screen reader does on the page changes the real queue. */
class SourceDownloadsTest : RenderScenes() {
    private val manager get() = Injekt.get<DownloadManager>()

    private fun queue() = manager.queueState.value.map { it.chapter.id }

    private fun Window.button(label: String): SemanticsNode = nodes().first { node ->
        label in node.label() && node.config.getOrNull(SemanticsActions.OnClick) != null
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `order, cancel with undo and the pause of one source`() {
        Window.configure(Look.Light)
        val downloads = queueDownloads(running = true)
        val (first, second, third, fourth) = downloads.map { it.chapter.id }
        val rest = downloads.drop(4).map { it.chapter.id }
        val window = screen(DownloadQueueScreen)
        window.settle(20)
        assertEquals("each source has its own pause", 3, window.nodes().count { node -> node.label().any { it.startsWith("Pause ") } })
        val density = window.activity.resources.displayMetrics.density
        window.nodes().filter { node -> node.config.getOrNull(SemanticsActions.OnClick) != null }.map { it.boundsInWindow }.filter { it.width > 0 && it.top > 200 && it.bottom < 1700 }
            .forEach { assertTrue("room for a finger: $it", it.width >= 48 * density - 1 && it.height >= 48 * density - 1) }

        val handles = window.nodes().filter { node -> node.label().any { it.startsWith("Move Night Bus") } }.map { it.boundsInWindow }
        window.drag(handles[0].center, handles[1].center.copy(y = handles[1].center.y + 20f)); window.settle(40)
        assertEquals("a drag moves the chapter in the queue", listOf(second, first, third, fourth) + rest, queue())
        window.drag(window.nodes().first { node -> node.label().any { it.startsWith("Move Night Bus") } }.boundsInWindow.center, handles[3].center.copy(y = handles[3].center.y + 500f)); window.settle(40)
        assertEquals("never past its source", rest, queue().drop(4))
        manager.reorderQueue { live -> downloads.map { d -> live.first { it.chapter.id == d.chapter.id } } }; window.settle(20)

        val actions = window.nodes().mapNotNull { it.config.getOrNull(SemanticsActions.CustomActions) }.first { it.isNotEmpty() }
        assertEquals("the first can only go down", listOf("Move down"), actions.map { it.label })
        actions.single().action(); window.settle(20)
        assertEquals("the same without a drag", listOf(second, first, third, fourth) + rest, queue())

        val source = downloads.first().source
        window.press(window.button("Pause ${source.name}").boundsInWindow.center); window.settle(20)
        assertEquals(setOf(source.id.toString()), Injekt.get<DownloadPreferences>().pausedSources().get())
        window.button("Resume ${source.name}")
        assertEquals("the others go on", 2, window.nodes().count { node -> node.label().any { it.startsWith("Pause ") } })
        assertTrue(manager.queueState.value.none { it.source == source && it.status == Download.State.ERROR })
        Injekt.get<DownloadPreferences>().pausedSources().delete(); window.settle(20)

        window.press(window.button("Cancel Night Bus to Minase 10").boundsInWindow.center); window.settle(20)
        assertEquals("one chapter less", listOf(second, third, fourth) + rest, queue())
        assertTrue(window.tap("Undo")); window.settle(20)
        assertEquals("back in its place", listOf(second, first, third, fourth) + rest, queue())

        // Three in a row are one message, and one Undo.
        val before = queue()
        fun cancelFirst() { window.press(window.nodes().first { node -> node.label().any { it.startsWith("Cancel ") } && node.boundsInWindow.top > 200 }.boundsInWindow.center); window.settle(8) }
        repeat(3) { cancelFirst() }
        assertEquals(before.drop(3), queue())
        assertEquals("one message", listOf("3 downloads cancelled"), window.nodes().flatMap { it.label() }.filter { "cancelled" in it }.distinct())
        val foot = window.activity.window.decorView.height
        assertTrue("off the gesture bar", window.bounds("3 downloads cancelled").bottom <= foot - 32 * density + 1)
        assertTrue(window.tap("Undo")); window.settle(20)
        assertEquals("all of them, as they stood", before, queue())

        // The time starts again with the second one, and what it ends stays cancelled.
        // It runs on the real clock.
        fun pass(millis: Long) { Thread.sleep(millis); window.settle(8) }
        cancelFirst(); pass(3500); cancelFirst(); pass(3500)
        window.button("Undo")
        pass(3000); window.settle(12)
        assertTrue("gone after its time", window.nodes().none { "Undo" in it.label() })
        assertEquals(before.drop(2), queue())
        window.close()
        forgetDownloads()
    }
}
