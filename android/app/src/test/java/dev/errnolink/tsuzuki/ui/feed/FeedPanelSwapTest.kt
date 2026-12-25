package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** One title making way for another in the panel, however quickly the covers are tapped. */
class FeedPanelSwapTest {
    private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + clock + Job())
    private var now = 0L
    private val panel = FeedPanelState(open = true).apply { needs = 500 }

    private fun title(key: String) = PanelTitle(key, FeedTitleGroup(1, key, null, emptyList(), isLibrary = true))
    private val a = title("a")
    private val b = title("b")
    private val c = title("c")

    init {
        panel.show(a)
        scope.launch { panel.run(reduced = false) }
        scope.launch { panel.runSwap(reduced = false) }
        frames(2)
    }

    @AfterEach fun end() = scope.cancel()

    private fun frames(count: Int) = List(count) {
        Snapshot.sendApplyNotifications()
        now += 16_000_000
        clock.sendFrame(now)
        Snapshot.sendApplyNotifications()
        panel.swapped()
    }

    /** How much of the title [key] shows, as the panel draws it. */
    private fun shown(key: String): Float = when (key) {
        panel.title?.key -> if (panel.leaving == null) 1f else (panel.swapped() * 2 - 1).coerceIn(0f, 1f)
        panel.leaving?.key -> (1 - panel.swapped() * 2).coerceIn(0f, 1f)
        else -> 0f
    }

    @Test
    fun `turning back halfway goes on at once`() {
        panel.show(b)
        frames(5)
        panel.show(a)
        val back = frames(6)
        assertTrue(back.zipWithNext().all { (before, after) -> after > before }, "stands still: $back")
        frames(20)
        assertEquals(1f, shown("a"))
    }

    @Test
    fun `whatever shows keeps its strength when a third cover is tapped`() {
        for (at in 1..12) {
            panel.show(b)
            frames(at)
            val before = listOf("a", "b").map(::shown)
            panel.show(c)
            val after = listOf("a", "b").map(::shown)
            assertTrue(before.zip(after).all { (x, y) -> abs(x - y) < 0.01f }, "after $at frames $before became $after")
            frames(20)
            panel.show(a)
            frames(20)
        }
    }
}
