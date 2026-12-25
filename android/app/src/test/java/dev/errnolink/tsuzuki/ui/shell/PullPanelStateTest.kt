package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.UpdateMiss
import dev.errnolink.tsuzuki.data.library.broughtTitles
import dev.errnolink.tsuzuki.sync.SyncActivity
import dev.errnolink.tsuzuki.sync.SyncResults
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus.Run
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import java.io.IOException

class PullPanelStateTest {
    private val idle = SyncActivity.Idle
    private var asks = 0
    private var cancels = 0
    private val retries = mutableListOf<Pair<List<Long>?, Boolean>>()
    private val panel = PullPanelState().apply {
        onAsk = { asks++ }
        onCancel = { cancels++ }
        onRetry = { ids, sync -> retries += ids to sync }
        begin(Run.Idle, SyncActivity.Idle)
    }

    @BeforeEach
    fun fresh() {
        SeenResults.update = null
        SeenResults.sync = null
    }

    private fun cover(id: Long) = MangaCover(id, 1, false, null, 0)
    private fun find(id: Long, chapters: Int = 1) = UpdateFind(cover(id), "Title $id", chapters)
    private fun miss(id: Long, source: String = "MangaDex", reason: MissReason = MissReason.NotAnswering) = UpdateMiss(cover(id), "Title $id", source, reason)

    /** Puts the page where it comes to rest. */
    private fun land() = runTest {
        val clock = BroadcastFrameClock()
        val job = launch(clock) { panel.move(reduced = false) }
        play(clock, 240)
        job.cancel()
    }

    private var now = 0L

    private fun TestScope.play(clock: BroadcastFrameClock, frames: Int, each: () -> Unit = {}) = repeat(frames) {
        Snapshot.sendApplyNotifications()
        runCurrent()
        now += 16_000_000
        clock.sendFrame(now)
        runCurrent()
        each()
    }

    private fun pull(dp: Float) {
        panel.drag(dp)
        panel.release(0f)
    }

    private fun swipeAway() {
        panel.drag(-60f)
        panel.release(0f)
    }

    @Test
    fun `far enough and let go starts one update, less springs back`() {
        panel.drag(100f)
        assertFalse(panel.armed)
        panel.release(0f)
        assertEquals(0, asks)
        assertFalse(panel.shown)
        land()
        assertEquals(0f, panel.y)

        panel.drag(130f)
        assertTrue(panel.armed)
        panel.drag(-40f)
        assertFalse(panel.armed, "back over the line it is no longer meant")
        panel.drag(60f)
        panel.release(0f)
        assertEquals(1, asks)
        assertTrue(panel.shown)
        assertEquals(PullKind.Waiting, panel.note.kind)
        land()
        assertEquals(59f, panel.y)
    }

    @Test
    fun `the page follows a finger back exactly as it came`() {
        panel.drag(150f)
        val far = panel.y
        panel.drag(40f)
        assertEquals(-40f, panel.drag(-40f), 0.01f)
        assertEquals(far, panel.y, 0.01f)
        assertEquals(-150f, panel.drag(-400f), 0.01f, "the rest is for the list")
        assertEquals(0f, panel.y)
    }

    @Test
    fun `covers open the gap further, and the result stays until it is swiped away`() {
        pull(200f)
        panel.take(Run.Working(true, 0, 48), idle)
        assertEquals(59f, panel.rest)
        panel.take(Run.Working(true, 9, 48, listOf(find(1))), idle)
        assertEquals(160f, panel.rest)
        val end = Run.Done(true, 0, 48, listOf(find(1), find(2, 4)))
        panel.take(end, idle)
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(5, panel.note.chapters)
        land()
        panel.passed()
        assertTrue(panel.shown, "nothing but the reader closes it")

        panel.drag(-15f)
        assertFalse(panel.release(0f))
        assertTrue(panel.shown, "a small swipe springs back")
        land()
        assertEquals(160f, panel.y)

        assertEquals(-30f, panel.drag(-30f), "one to one")
        assertTrue(panel.release(0f))
        assertEquals(PullKind.Found, panel.note.kind, "it keeps its words on the way out")
        land()
        assertEquals(PullKind.Pull, panel.note.kind)
        assertEquals(0f, panel.y)
    }

    @Test
    fun `nothing new closes by itself`() {
        pull(200f)
        panel.take(Run.Working(true, 0, 48), idle)
        panel.take(Run.Done(true, 0, 48), idle)
        assertEquals(PullKind.Nothing, panel.note.kind)
        panel.passed()
        assertFalse(panel.shown)
        assertEquals(PullKind.Nothing, panel.note.kind)
        land()
        assertEquals(PullKind.Pull, panel.note.kind)
    }

    @Test
    fun `a check that was swiped away goes on unseen, and a pull shows it as it stands`() {
        pull(200f)
        panel.take(Run.Working(true, 6, 48), idle)
        land()
        swipeAway()
        land()
        panel.take(Run.Working(true, 20, 48, listOf(find(1))), idle)
        assertFalse(panel.shown)
        assertEquals(0f, panel.rest)

        panel.drag(60f)
        assertEquals(PullKind.Checking, panel.note.kind)
        assertEquals(20, panel.note.done)
        assertFalse(panel.armed)
        panel.release(0f)
        assertTrue(panel.shown)
        assertEquals(1, asks, "it shows the one that runs and starts none")
        land()
        assertEquals(160f, panel.y)
    }

    @Test
    fun `what ended unseen is never shown, and the next pull starts over`() {
        pull(200f)
        panel.take(Run.Working(true, 6, 48), idle)
        land()
        swipeAway()
        land()
        panel.take(Run.Done(true, 0, 48, listOf(find(1))), idle)
        assertFalse(panel.shown)
        assertFalse(panel.pending)
        panel.drag(200f)
        assertEquals(PullKind.Pull, panel.note.kind)
        panel.release(0f)
        assertEquals(2, asks)
    }

    @Test
    fun `a check that ends while the finger pulls it out shows its result`() {
        panel.take(Run.Working(false, 40, 48), idle)
        panel.drag(70f)
        val there = panel.y
        panel.take(Run.Done(false, 0, 48, listOf(find(1))), idle)
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(there, panel.y)
        panel.drag(4f)
        assertEquals(there + 4f, panel.y, 0.01f)
    }

    @Test
    fun `the update that starts after the panel was swiped away does not open it again`() {
        pull(200f)
        panel.take(Run.Idle, SyncActivity.Working(true))
        assertEquals(PullKind.Waiting, panel.note.kind, "a sync is no answer to who asked for an update")
        land()
        swipeAway()
        panel.take(Run.Idle, SyncActivity.Done(1, true))
        panel.take(Run.Working(true), idle)
        assertFalse(panel.shown)
    }

    @Test
    fun `an update in the background shows nothing until it is pulled out`() {
        panel.take(Run.Working(false, 3, 48), idle)
        assertFalse(panel.shown)
        pull(50f)
        assertTrue(panel.shown)
        assertEquals(0, asks)

        swipeAway()
        panel.take(Run.Failed(false), idle)
        assertFalse(panel.shown)
        assertFalse(panel.pending)
    }

    @Test
    fun `an update that begins by itself under an open result changes nothing, and a pull shows it as it stands`() {
        pull(200f)
        val finds = listOf(find(1), find(2, 4))
        panel.take(Run.Working(true, 48, 48, finds), idle)
        panel.take(Run.Done(true, 0, 48, finds), idle)
        land()
        val room = panel.rest
        panel.take(Run.Working(false, 3, 48), idle)
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(5, panel.note.chapters)
        assertEquals(room, panel.rest)

        // A pull looks at it, and starts nothing.
        panel.drag(30f)
        assertEquals(PullKind.Checking, panel.note.kind)
        assertEquals(3, panel.note.done)
        assertFalse(panel.armed)
        panel.release(0f)
        assertTrue(panel.shown)
        assertEquals(1, asks)
        land()

        // Swiped away while it runs: unseen, and the next pull shows it as it stands.
        swipeAway()
        land()
        assertFalse(panel.shown)
        assertEquals(0f, panel.rest)
        panel.take(Run.Working(false, 20, 48), idle)
        assertFalse(panel.shown)
        panel.drag(60f)
        assertEquals(PullKind.Checking, panel.note.kind)
        assertEquals(20, panel.note.done)
        panel.release(0f)
        assertTrue(panel.shown)
        assertEquals(1, asks, "it shows the one that runs and starts none")
    }

    @Test
    fun `how an update that began by itself ended is not said over an open result`() {
        pull(200f)
        val finds = listOf(find(1))
        panel.take(Run.Working(true, 48, 48, finds), idle)
        panel.take(Run.Done(true, 0, 48, finds), idle)
        panel.take(Run.Working(false, 3, 48), idle)
        panel.take(Run.Done(false, 0, 48, listOf(find(5))), idle)
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(listOf(1L), panel.note.finds.map { it.cover.mangaId })
        assertTrue(panel.shown)

        // Swiped away it is old news: the next pull starts over.
        swipeAway()
        land()
        assertFalse(panel.pending)
        panel.drag(200f)
        assertEquals(PullKind.Pull, panel.note.kind)
        panel.release(0f)
        assertEquals(2, asks)
    }

    @Test
    fun `an update that begins by itself does not cover a sync that is on show`() {
        val syncing = SyncActivity.Working(true)
        panel.take(Run.Idle, syncing)
        assertEquals(PullKind.Syncing, panel.note.kind)
        panel.take(Run.Working(false, 3, 48), syncing)
        assertEquals(PullKind.Syncing, panel.note.kind)
        panel.take(Run.Done(false, 0, 48), syncing)
        assertEquals(PullKind.Syncing, panel.note.kind)
        panel.take(Run.Idle, SyncActivity.Failed("No route", true))
        assertEquals(PullKind.SyncBroken, panel.note.kind)
        assertTrue(panel.shown)
    }

    @Test
    fun `an update asked for elsewhere opens the gap, unless its banner is switched off`() {
        panel.take(Run.Working(true), idle, showUpdates = false)
        assertFalse(panel.shown)
        panel.take(Run.Idle, idle)
        panel.take(Run.Working(true), idle)
        assertTrue(panel.shown)
    }

    @Test
    fun `an update that is over at once still says how it ended`() {
        panel.take(Run.Failed(true), idle)
        assertTrue(panel.shown)
        assertEquals(PullKind.Broken, panel.note.kind)
        swipeAway()
        panel.take(Run.Done(false, 0, 48, listOf(find(1))), idle)
        assertFalse(panel.shown || panel.pending)
    }

    @Test
    fun `an ask while one runs opens the gap on it`() {
        panel.take(Run.Working(false, 3, 48), idle)
        panel.look()
        assertTrue(panel.shown)
        assertEquals(PullKind.Checking, panel.note.kind)

        panel.take(Run.Idle, idle)
        assertFalse(panel.shown, "it ended without a word")
    }

    @Test
    fun `an ask that nothing answers is given up`() {
        panel.look()
        assertTrue(panel.lookingForNothing)
        panel.giveUp()
        assertFalse(panel.shown)
        land()
        assertEquals(PullKind.Pull, panel.note.kind)
    }

    @Test
    fun `cancel closes the gap, and what comes in after it stays unseen`() {
        pull(200f)
        val run = Run.Working(true, 6, 48, listOf(find(1)))
        panel.take(run, idle)
        land()
        panel.cancel()
        assertEquals(1, cancels)
        assertFalse(panel.shown)
        assertEquals(PullKind.Checking, panel.note.kind)
        panel.take(run.copy(done = 7), idle)
        assertFalse(panel.shown)
        panel.take(Run.Idle, idle)
        land()
        assertEquals(0f, panel.y)
        assertEquals(PullKind.Pull, panel.note.kind)
    }

    @Test
    fun `cancel before the update has begun does not leave a wish behind`() {
        pull(200f)
        panel.cancel()
        land()
        panel.drag(20f)
        assertEquals(PullKind.Pull, panel.note.kind)
        panel.release(0f)
        assertFalse(panel.shown)
    }

    @Test
    fun `retry asks only for the titles that failed`() {
        pull(200f)
        panel.take(Run.Working(true, 0, 48), idle)
        panel.take(Run.Done(true, 3, 48, emptyList(), listOf(miss(4), miss(7), miss(9))), idle)
        assertEquals(3, panel.note.missed)
        assertTrue(panel.note.retry)
        assertEquals(160f, panel.rest)
        panel.retry()
        assertEquals(listOf(listOf(4L, 7L, 9L) to false), retries)
        assertTrue(panel.shown)
        assertEquals(PullKind.Waiting, panel.note.kind)
        assertEquals(1, asks)
    }

    @Test
    fun `retry stays with the titles that failed, however many fail and however often it is pressed`() {
        val status = LibraryUpdateStatus()
        val failed = listOf(miss(4), miss(7), miss(9))
        /** One pass through [total] titles of which [misses] failed, as the job reports it. */
        fun pass(total: Int, misses: List<UpdateMiss>, brokeOff: Boolean = false): Run {
            runBlocking { status.start(userStarted = true) }
            status.count(misses.size, total)
            misses.forEach(status::missed)
            status.finish(failed = brokeOff, missed = misses.size)
            return status.run.value
        }
        pull(200f)
        panel.take(pass(48, failed), idle)
        repeat(4) { round ->
            assertEquals(listOf(4L, 7L, 9L), panel.note.misses.map { it.cover.mangaId })
            assertTrue(panel.note.retry)
            panel.retry()
            assertEquals(listOf(4L, 7L, 9L) to false, retries.last(), "$round: those three alone, again")
            // All three fail again: still theirs alone, never the whole library.
            panel.take(pass(3, failed), idle)
            assertEquals(PullKind.Found, panel.note.kind, "$round: a pass that went through is not a run that broke off")
        }
        assertTrue(retries.all { it.first == listOf(4L, 7L, 9L) })

        // Only a run that broke off before it was through is tried again as a whole.
        panel.take(pass(3, emptyList(), brokeOff = true), idle)
        assertEquals(PullKind.Broken, panel.note.kind)
        panel.retry()
        assertEquals(null to false, retries.last())
    }

    @Test
    fun `an update that broke off is tried again as a whole`() {
        pull(200f)
        panel.take(Run.Working(true, 0, 48), idle)
        panel.take(Run.Failed(true), idle)
        assertEquals(PullKind.Broken, panel.note.kind)
        panel.retry()
        assertEquals(listOf(null to false), retries)
    }

    @Test
    fun `both at once make one line, the update first`() {
        val syncing = SyncActivity.Working(true)
        panel.take(Run.Idle, syncing)
        assertEquals(PullKind.Syncing, panel.note.kind)
        panel.take(Run.Working(true, 3, 48), syncing)
        assertEquals(PullKind.Checking, panel.note.kind)
        val failed = SyncActivity.Failed("No route", true)
        panel.take(Run.Working(true, 5, 48), failed)
        assertEquals(PullKind.Checking, panel.note.kind)
        panel.take(Run.Done(true, 0, 48), failed)
        assertEquals(PullKind.Nothing, panel.note.kind)
        panel.passed()
        assertTrue(panel.shown)
        assertEquals(PullKind.SyncBroken, panel.note.kind, "the other had to wait for it")
        assertEquals("No route", panel.note.reason)
        swipeAway()
        assertFalse(panel.shown)
        land()
        assertFalse(panel.pending)
    }

    @Test
    fun `a pull starts the update also while a sync runs`() {
        panel.take(Run.Idle, SyncActivity.Working(false))
        panel.drag(200f)
        assertEquals(PullKind.Pull, panel.note.kind)
        assertTrue(panel.armed)
        panel.release(0f)
        assertEquals(1, asks)
        assertEquals(PullKind.Waiting, panel.note.kind)
        panel.take(Run.Working(true, 0, 4), SyncActivity.Working(false))
        assertEquals(PullKind.Checking, panel.note.kind)
    }

    @Test
    fun `a sync that fails beside an update leaves the update alone, and is tried again alone`() {
        pull(200f)
        panel.take(Run.Idle, SyncActivity.Working(false))
        val failed = SyncActivity.Failed("The key is wrong", false)
        panel.take(Run.Idle, failed)
        assertEquals(PullKind.Waiting, panel.note.kind)
        panel.take(Run.Working(true, 1, 4), failed)
        assertEquals(PullKind.Checking, panel.note.kind)
        panel.take(Run.Done(true, 0, 4), failed)
        assertEquals(PullKind.Nothing, panel.note.kind)
        panel.passed()
        assertEquals(PullKind.SyncBroken, panel.note.kind)
        panel.retry()
        assertEquals(listOf(null to true), retries)
    }

    @Test
    fun `a quiet sync that outlasts the update is not said, but what it brings is`() {
        val syncing = SyncActivity.Working(false)
        pull(200f)
        panel.take(Run.Working(true, 0, 4), syncing)
        val done = Run.Done(true, 0, 4)
        panel.take(done, syncing)
        panel.passed()
        assertFalse(panel.shown)
        land()
        panel.take(done, SyncActivity.Done(1, false, listOf(find(1, 3))))
        assertTrue(panel.pending)
    }

    @Test
    fun `a sync tried again alone shows the sync and ends in its own result`() {
        fun failed(why: String) {
            panel.take(Run.Idle, SyncActivity.Working(true))
            panel.take(Run.Idle, SyncActivity.Failed(why, true))
        }
        failed("No route")
        assertEquals(PullKind.SyncBroken, panel.note.kind)
        panel.retry()
        assertEquals(null to true, retries.single())

        panel.take(Run.Idle, SyncActivity.Working(true))
        assertEquals(PullKind.Syncing, panel.note.kind)
        panel.take(Run.Idle, SyncActivity.Done(1, true))
        assertEquals(PullKind.Synced, panel.note.kind)
        panel.passed()
        land()
        assertEquals(PullKind.Pull, panel.note.kind, "it ended, and nothing waits behind it")
        assertFalse(panel.shown)

        // It fails again: tried again alone, never as a library update.
        failed("No route again")
        assertEquals(PullKind.SyncBroken, panel.note.kind)
        assertEquals("No route again", panel.note.reason)
        panel.retry()
        assertEquals(null to true, retries.last())
        assertEquals(0, asks)

        // What it brought is shown.
        panel.take(Run.Idle, SyncActivity.Working(true))
        panel.take(Run.Idle, SyncActivity.Done(2, true, listOf(find(3, 2))))
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(2, panel.note.chapters)

        // A sync that never begins is not waited on forever.
        failed("No route a third time")
        panel.retry()
        panel.take(Run.Idle, idle)
        assertTrue(panel.lookingForNothing)
        panel.giveUp()
        land()
        assertEquals(PullKind.Pull, panel.note.kind)
    }

    @Test
    fun `a quiet sync speaks only when it brought chapters or needs the reader`() {
        panel.take(Run.Idle, SyncActivity.Working(false))
        assertFalse(panel.shown)
        panel.take(Run.Idle, SyncActivity.Done(1, false))
        assertFalse(panel.shown || panel.pending)

        panel.take(Run.Idle, SyncActivity.Working(false))
        panel.take(Run.Idle, SyncActivity.Done(2, false, listOf(find(1, 3))))
        assertFalse(panel.shown, "it waits for the page to be at its top")
        assertTrue(panel.pending)
        panel.showPending()
        assertEquals(PullKind.Found, panel.note.kind)
        assertEquals(3, panel.note.chapters)
        swipeAway()
        land()

        panel.take(Run.Idle, SyncActivity.Working(false))
        panel.take(Run.Idle, SyncActivity.Failed("The key is wrong", false))
        assertTrue(panel.pending)
    }

    @Test
    fun `a sync that nobody asked for fails quietly until it has failed again and again`() {
        SyncResults.worked(manual = false)
        fun run(error: Exception): Boolean {
            SyncActivity.start(userStarted = false)
            SyncResults.failed(error, manual = false)
            return pullNote(PullFacts(sync = SyncActivity.state.value)).kind == PullKind.SyncBroken
        }
        val off = IOException("Failed to connect to /192.168.1.20:8080")
        assertEquals(listOf(false, false, true, true), List(4) { run(off) })
        SyncResults.worked(manual = false)
        assertFalse(run(off))
        assertTrue(run(IllegalStateException("The key is wrong")), "nobody can fix this by waiting")
        SyncResults.worked(manual = false)
        SyncActivity.idle()
    }

    @Test
    fun `old results are no news to a new window, but an open one keeps what it showed`() {
        val done = Run.Done(true, 0, 48, listOf(find(1)))
        PullPanelState().apply { begin(done, idle) }.let { assertFalse(it.shown || it.pending) }
        SeenResults.update = null
        PullPanelState(open = true).apply { begin(done, idle) }.let {
            assertTrue(it.shown)
            assertEquals(PullKind.Found, it.note.kind)
        }
    }

    @Test
    fun `a finger catches the page in the middle of its spring and nothing pulls at it any more`() = runTest {
        pull(110f)
        val clock = BroadcastFrameClock()
        val job = launch(clock) { panel.move(reduced = false) }
        play(clock, 6)
        val caught = panel.y
        assertTrue(caught in 5f..75f, "$caught")
        assertTrue(panel.moving)
        panel.hold()
        play(clock, 20) { assertEquals(caught, panel.y) }
        panel.drag(120f)
        val there = panel.y
        assertTrue(there > caught)
        play(clock, 20) { assertEquals(there, panel.y) }
        panel.release(0f)
        assertEquals(1, asks)
        play(clock, 240)
        assertEquals(59f, panel.y)
        job.cancel()
    }

    @Test
    fun `it moves without a jump, also when covers open the gap on the way`() = runTest {
        val clock = BroadcastFrameClock()
        val job = launch(clock) { panel.move(reduced = false) }
        pull(200f)
        var last = panel.y
        val steps = mutableListOf<Float>()
        val note = { steps += panel.y - last; last = panel.y }
        play(clock, 5, note)
        panel.take(Run.Working(true, 9, 48, listOf(find(1))), idle)
        play(clock, 120, note)
        assertEquals(160f, panel.y)
        // Between two frames the speed changes by no more than the spring can do to it.
        steps.zipWithNext { a, b -> assertTrue(kotlin.math.abs(b - a) < 14f, "$steps") }
        job.cancel()
    }

    @Test
    fun `a quick swipe takes the page to its place and hands the list the speed that is left`() = runTest {
        pull(200f)
        panel.take(Run.Working(true, 9, 48, listOf(find(1))), idle)
        land()
        panel.drag(-40f)
        assertTrue(panel.release(-2000f))
        val clock = BroadcastFrameClock()
        var left = 0f
        val job = launch(clock) { left = panel.flingShut(-2000f, exponentialDecay(1f)) }
        val ys = mutableListOf<Float>()
        play(clock, 30) { ys += panel.y }
        assertTrue(job.isCompleted)
        assertEquals(0f, panel.y)
        assertTrue(left in -2000f..-900f, "$left")
        assertEquals(ys.sortedDescending(), ys)
    }

    @Test
    fun `reduced motion does not swing past its place`() = runTest {
        val clock = BroadcastFrameClock()
        val job = launch(clock) { panel.move(reduced = true) }
        pull(200f)
        var least = 999f
        play(clock, 100) { least = minOf(least, panel.y) }
        assertTrue(least >= 58.9f, "$least")
        job.cancel()
    }

    @Test
    fun `the status hands on what was found and missed`() {
        val status = LibraryUpdateStatus()
        runBlocking { status.start(userStarted = true) }
        status.count(1, 3)
        status.found(find(5))
        status.missed(miss(6))
        status.finish(failed = false, missed = 1)
        val end = status.run.value as Run.Done
        assertEquals(listOf(5L) to listOf(6L), end.finds.map { it.cover.mangaId } to end.misses.map { it.cover.mangaId })
        runBlocking { status.start(userStarted = true, chapters = false) }
        status.count(3, 3)
        status.finish(failed = false, missed = 0)
        assertEquals(PullKind.Updated, pullNote(PullFacts(status.run.value)).kind)
    }

    @Test
    fun `the next batch of a selection goes on under the same run`() {
        val status = LibraryUpdateStatus()
        runBlocking { status.start(userStarted = true) }
        status.count(1000, 1000)
        status.found(find(5))
        status.handOn(1000)
        status.count(3, 250)
        val run = status.run.value as Run.Working
        assertEquals(1003 to 1250, run.done to run.total)
        assertEquals(listOf(5L), run.finds.map { it.cover.mangaId }, "what the batch before found is not replaced")
    }

    @Test
    fun `why titles failed is said once, with the source when it was one`() {
        assertNull(missCause(emptyList()))
        assertEquals(MissReason.NotAnswering to "MangaDex", missCause(listOf(miss(1), miss(2), miss(3, "Bato", MissReason.NoChapters))))
        assertEquals(MissReason.Refused to null, missCause(listOf(miss(1, "Bato", MissReason.Refused), miss(2, reason = MissReason.Refused))))
        assertEquals(MissReason.Offline, MissReason.of(IOException("x"), online = false))
        assertEquals(MissReason.NotAnswering, MissReason.of(IllegalStateException(IOException("x")), online = true))
        assertEquals(MissReason.Unreadable, MissReason.of(IllegalStateException("x"), online = true))
        assertEquals(MissReason.Refused, MissReason.of(eu.kanade.tachiyomi.network.HttpException(403), online = true))
        assertEquals(MissReason.NotAnswering, MissReason.of(eu.kanade.tachiyomi.network.HttpException(502), online = true))
    }

    @Test
    fun `a run that stopped says why only when its cause is one a reader can use`() {
        assertEquals(MissReason.Offline, MissReason.ofRun(IOException("x"), online = false))
        assertEquals(MissReason.Refused, MissReason.ofRun(IllegalStateException(eu.kanade.tachiyomi.network.HttpException(403)), online = true))
        assertNull(MissReason.ofRun(IllegalStateException("disk I/O error"), online = true), "nothing is claimed about a failure that is none of these")
    }

    @Test
    fun `a sync brought the titles that hold more chapters than before`() {
        fun manga(id: Long) = Manga.create().copy(id = id)
        val brought = broughtTitles(mapOf(1L to 4L, 2L to 5L, 3L to 6L), listOf(manga(1) to 4L, manga(2) to 7L, manga(3) to 2L, manga(9) to 3L))
        assertEquals(listOf(2L to 2, 9L to 3), brought.map { it.cover.mangaId to it.chapters })
    }

    @Test
    fun `the reason of a failed sync names no address, key or class`() {
        assertEquals("Failed to connect", syncReason("Failed to connect to /192.168.1.20:8080"))
        assertEquals("Failed to connect", syncReason("Failed to connect to [fe80::1a2b:3c4d:5e6f:7a8b]:8080"))
        assertEquals("Unable to resolve host : No address associated with hostname", syncReason("Unable to resolve host \"my-pc.lan\": No address associated with hostname"))
        assertEquals("SyncYomi authentication failed (401): check the API key", syncReason("SyncYomi authentication failed (401): check the API key"))
        assertEquals("Failed to download sync data", syncReason("Failed to download sync data: https://dav.example.com/me?token=abc"))
        assertEquals("Bad key", syncReason("Bad key 0123456789abcdef0123456789abcdef"))
        assertNull(syncReason("SocketTimeoutException"))
        assertNull(syncReason("{\"error\":\"no\"}"))
        assertNull(syncReason(""))
    }

    // A page that loads its own things

    private var stops = 0
    private var again = 0
    private val page = PullPanelState().apply {
        lineRoom = 59f
        onAsk = { asks++ }
        onCancel = { stops++ }
        onRetry = { _, _ -> again++ }
        begin(PullLoad.Idle, PullWords("Loading Lantern", "Could not load Lantern"), cancel = true)
    }

    private fun PullPanelState.pulled(by: Float = 200f) { drag(by); release(0f) }

    @Test
    fun `a page's pull starts one load, and the end closes the gap without a word`() {
        page.drag(200f)
        assertTrue(page.armed)
        assertEquals("Loading Lantern", page.note.words?.loading)
        page.release(0f)
        assertEquals(PullKind.Loading, page.note.kind, "at once, before the load has shown itself")
        assertEquals(59f, page.rest)
        page.take(PullLoad.Working)
        page.pulled(60f)
        assertEquals(1, asks, "a second pull starts nothing")
        page.take(PullLoad.Idle)
        assertFalse(page.shown)
        assertEquals(PullKind.Loading, page.note.kind, "it keeps its words on the way out")
    }

    @Test
    fun `a load that nobody pulled for opens nothing, and a pull shows it and starts none`() {
        page.take(PullLoad.Working)
        assertFalse(page.shown)
        page.drag(200f)
        assertFalse(page.armed)
        assertEquals(PullKind.Loading, page.note.kind)
        page.release(0f)
        assertTrue(page.shown)
        assertEquals(0, asks)
        page.leave()
        page.take(PullLoad.Failed("Offline"))
        assertFalse(page.shown, "the page itself says why it is empty")
        page.drag(200f)
        assertEquals(PullKind.Pull, page.note.kind)
    }

    @Test
    fun `a load that failed stays with its reason until it is tried again or swiped away`() {
        page.pulled()
        page.take(PullLoad.Working)
        page.take(PullLoad.Failed("Offline"))
        assertTrue(page.shown)
        assertEquals(PullKind.LoadBroken, page.note.kind)
        assertEquals("Offline", page.note.reason)
        assertTrue(page.note.retry)
        page.passed()
        assertTrue(page.shown)
        page.retry()
        assertEquals(1, again)
        assertEquals(PullKind.Loading, page.note.kind)
        page.take(PullLoad.Working)
        page.take(PullLoad.Failed("Offline"))
        assertEquals(PullKind.LoadBroken, page.note.kind)
        page.leave()
        assertFalse(page.shown)
        page.drag(200f)
        assertEquals(PullKind.Pull, page.note.kind, "the next pull starts over")
    }

    @Test
    fun `a load can be cancelled, and one that never began gives the page back`() {
        page.pulled()
        page.take(PullLoad.Working)
        page.cancel()
        assertEquals(1, stops)
        assertFalse(page.shown)
        page.take(PullLoad.Idle)
        page.pulled()
        assertTrue(page.lookingForNothing)
        page.giveUp()
        assertFalse(page.shown)
    }

    @Test
    fun `a failure of one source is not said about the next`() {
        page.pulled()
        page.take(PullLoad.Working)
        page.take(PullLoad.Failed("Offline"))
        page.call(PullWords("Loading Harbor", "Could not load Harbor"), cancel = true, another = true)
        assertFalse(page.shown)
        assertEquals("Could not load Lantern", page.note.words?.failed)
    }

    @Test
    fun `a gap belongs to the page on top, and goes back to the one below`() {
        val feed = PullOwner({ true }) { asks += 1 }
        val calendar = PullOwner({ false }) { asks += 10 }
        panel.enter(feed)
        panel.enter(calendar)
        assertFalse(panel.atTop())
        assertFalse(panel.isFront(feed))
        panel.onAsk()
        assertEquals(10, asks)
        panel.exit(calendar)
        assertTrue(panel.atTop())
        panel.onAsk()
        assertEquals(11, asks)
    }
}
