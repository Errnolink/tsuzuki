package dev.errnolink.tsuzuki.reader.engine

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/*
 * Work of the reader that only makes sense while it can be seen. It ends when the reader is
 * covered or closed, and nothing here wakes up on a timer while there is nothing to do.
 */

/**
 * Calls [onTick] at once and then every [interval] seconds while [enabled] is on, the menu is away
 * and the reader is visible. While the menu is open it waits for the menu to close.
 */
suspend fun runAutoScroll(
    interval: Flow<Float>,
    enabled: Flow<Boolean>,
    menuVisible: Flow<Boolean>,
    lifecycle: Lifecycle,
    onTick: () -> Unit,
) {
    combine(interval, enabled, ::Pair)
        .distinctUntilChanged()
        .collectLatest { (seconds, on) ->
            if (!on) return@collectLatest
            val pause = seconds.toDouble().seconds.coerceAtLeast(ShortestAutoScroll)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    menuVisible.first { visible -> !visible }
                    onTick()
                    delay(pause)
                }
            }
        }
}

/**
 * Hands the custom brightness to [onValue] while [enabled] is on, and 0 (the brightness of the
 * system) when it is off. Dragging the slider sets it at most ten times a second; the first and
 * the last value always arrive.
 */
suspend fun followCustomBrightness(
    enabled: Flow<Boolean>,
    value: Flow<Int>,
    lifecycle: Lifecycle,
    onValue: (Int) -> Unit,
) {
    enabled
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on) value.distinctUntilChanged() else flowOf(0) }
        .flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
        .conflate()
        .collect {
            onValue(it)
            delay(BrightnessStep)
        }
}

/** A stored interval of zero or less must not turn into a loop without a pause. */
private val ShortestAutoScroll: Duration = 100.milliseconds
private val BrightnessStep: Duration = 100.milliseconds
