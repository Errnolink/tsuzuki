package dev.errnolink.tsuzuki.reader.engine

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The reader does nothing on a timer unless it is visible and has something to do. */
@OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)
class ReaderBatteryTest {

    private val clock = StandardTestDispatcher()

    /** Counts every time something is run or waits for the clock: each is a wake-up on a phone. */
    private inner class CountingDispatcher : CoroutineDispatcher(), Delay by (clock as Delay) {
        var wakeUps = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            wakeUps++
            clock.dispatch(context, block)
        }
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            wakeUps++
            (clock as Delay).scheduleResumeAfterDelay(timeMillis, continuation)
        }
    }

    private val dispatcher = CountingDispatcher()
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        owner.registry.currentState = Lifecycle.State.RESUMED
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    /** Wake-ups in one minute in which nothing changes. */
    private fun TestScope.wakeUpsInAMinute(): Int {
        runCurrent()
        val before = dispatcher.wakeUps
        advanceTimeBy(60_000)
        return dispatcher.wakeUps - before
    }

    private val interval = MutableStateFlow(3f)
    private val on = MutableStateFlow(true)
    private val menu = MutableStateFlow(false)
    private var ticks = 0

    private fun TestScope.autoScroll() =
        backgroundScope.launch(dispatcher) { runAutoScroll(interval, on, menu, owner.lifecycle) { ticks++ } }

    @Test
    fun `auto scroll ticks at once and then at its interval`() = runTest(clock) {
        autoScroll()
        runCurrent()
        assertEquals(1, ticks)
        advanceTimeBy(9_001)
        assertEquals(4, ticks)
    }

    @Test
    fun `auto scroll stops when the reader is not visible and goes on when it is`() = runTest(clock) {
        autoScroll()
        runCurrent()
        owner.registry.currentState = Lifecycle.State.CREATED
        assertEquals(0, wakeUpsInAMinute(), "Nothing may wake up behind another app")
        advanceTimeBy(60_000)
        assertEquals(1, ticks)
        owner.registry.currentState = Lifecycle.State.RESUMED
        runCurrent()
        assertEquals(2, ticks)
    }

    @Test
    fun `auto scroll waits for the menu without polling`() = runTest(clock) {
        menu.value = true
        autoScroll()
        assertEquals(0, wakeUpsInAMinute(), "The open menu is waited for, not asked ten times a second")
        assertEquals(0, ticks)
        menu.value = false
        runCurrent()
        assertEquals(1, ticks)
    }

    @Test
    fun `auto scroll that is off has no timer, and a broken interval still pauses`() = runTest(clock) {
        on.value = false
        autoScroll()
        assertEquals(0, wakeUpsInAMinute())
        interval.value = -1f
        on.value = true
        advanceTimeBy(1_001)
        assertTrue(ticks in 10..11, "$ticks ticks in a second")
    }

    private val custom = MutableStateFlow(true)
    private val brightness = MutableStateFlow(40)
    private val shown = mutableListOf<Int>()

    private fun TestScope.follow() =
        backgroundScope.launch(dispatcher) {
            followCustomBrightness(custom, brightness, owner.lifecycle) { shown += it }
        }

    @Test
    fun `a brightness that stays the same is set once and leaves no timer`() = runTest(clock) {
        follow()
        advanceTimeBy(150)
        assertEquals(listOf(40), shown)
        assertEquals(0, wakeUpsInAMinute(), "sample() woke up every 100 ms here")
    }

    @Test
    fun `switching custom brightness off ends following the value`() = runTest(clock) {
        follow()
        advanceTimeBy(150)
        repeat(3) {
            custom.value = false
            advanceTimeBy(150)
            custom.value = true
            advanceTimeBy(150)
        }
        custom.value = false
        advanceTimeBy(150)
        assertEquals(0, shown.last())
        val before = shown.size
        brightness.value = 80
        advanceTimeBy(500)
        assertEquals(before, shown.size, "The slider must not light the screen while it is off: $shown")
    }

    @Test
    fun `dragging the slider sets few values and always the last`() = runTest(clock) {
        follow()
        advanceTimeBy(150)
        for (v in 41..90) {
            brightness.value = v
            advanceTimeBy(10)
        }
        advanceTimeBy(200)
        assertEquals(90, shown.last())
        assertTrue(shown.size <= 8, "$shown")
    }

    @Test
    fun `brightness is not touched behind another app and is right on return`() = runTest(clock) {
        follow()
        advanceTimeBy(150)
        owner.registry.currentState = Lifecycle.State.CREATED
        runCurrent()
        brightness.value = 10
        assertEquals(0, wakeUpsInAMinute())
        assertEquals(listOf(40), shown)
        owner.registry.currentState = Lifecycle.State.RESUMED
        advanceTimeBy(150)
        assertEquals(10, shown.last())
    }
}
