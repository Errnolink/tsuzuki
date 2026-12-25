package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.chase
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/** The app's one status: the chip in the top row of Library and Feed, and the card it grows into. */
@Stable
class StatusLayerState {
    /** What is worth saying now. */
    internal var note: StatusNote? by mutableStateOf<StatusNote?>(null)

    var open by mutableStateOf(false)
        internal set

    /** Acts on the kind that is shown: open the queue, turn off. */
    internal var act: (StatusKind) -> Unit = {}

    /** The card is out by this much. */
    internal val growth = Animatable(0f)

    /** What the card takes from the page when it is all out; see [StatusSlot]. */
    internal var cardRoom by mutableStateOf(0.dp)

    /** How far the pages with a chip are moved down now. Read it in layout only. */
    fun room(): Dp {
        val left = 1f - growth.value.coerceIn(0f, 1f)
        // A little ahead of the card, which would otherwise pass over the covers on its way down.
        return cardRoom * (1f - left * sqrt(left))
    }

    internal fun collapse() {
        open = false
    }
}

val LocalStatusLayer = staticCompositionLocalOf<StatusLayerState?> { null }

/** True while this is, but not for what is over at once, and never for a blink. */
fun Flow<Boolean>.steadily(
    showAfterMillis: Long = 300,
    minVisibleMillis: Long = 600,
): Flow<Boolean> = channelFlow {
    var showing = false
    var showJob: Job? = null
    var minHoldJob: Job? = null
    var hideJob: Job? = null
    coroutineScope {
        collect { running ->
            if (running) {
                hideJob?.cancel()
                hideJob = null
                if (!showing && showJob == null) {
                    showJob = launch {
                        delay(showAfterMillis)
                        showJob = null
                        showing = true
                        minHoldJob = launch { delay(minVisibleMillis) }
                        send(true)
                    }
                }
            } else {
                showJob?.cancel()
                showJob = null
                if (showing && hideJob == null) {
                    val hold = minHoldJob
                    hideJob = launch {
                        hold?.join()
                        showing = false
                        minHoldJob = null
                        hideJob = null
                        send(false)
                    }
                }
            }
        }
    }
}

/** The room a floating thing keeps to the bar and to the foot of the screen. */
private val FloatGap = 12.dp

/** Foot of whatever floats above the bar, or above the foot of the screen where there is none. */
@Composable
private fun floatingInset(): Dp {
    val foot = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bar = if (rememberNavigationPlace() != NavigationPlace.Bottom) 0.dp else LocalShellBottomPadding.current - ShellBottomBarChrome.VerticalPadding
    return maxOf(foot, bar) + FloatGap
}

/** Keeps toasts off the bar, the gesture area and the sides of the screen. */
@Composable
fun Modifier.statusToastPadding(): Modifier {
    val inset by animateDpAsState(
        floatingInset(),
        animationSpec = if (TsuzukiTheme.motion.reduced) snap() else M3Motion.standard(M3Motion.Medium1),
        label = "toast inset",
    )
    return padding(start = TsuzukiSpacing.gutter, end = TsuzukiSpacing.gutter, bottom = inset)
}

/** Chooses what the chip says, for how long, and what its button does. */
@Composable
internal fun StatusLayerHost(
    state: StatusLayerState,
    facts: StatusFacts,
    openDownloadQueue: () -> Unit,
    turnOff: (StatusKind) -> Unit,
) {
    val reduced = TsuzukiTheme.motion.reduced
    val now = statusNote(facts)
    val running = rememberUpdatedState(now?.kind?.running == true)
    var steady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { snapshotFlow { running.value }.steadily().collectLatest { steady = it } }
    var last by remember { mutableStateOf<StatusNote?>(null) }
    val note = when {
        now?.kind?.running == true -> if (steady) now else statusNote(facts, running = false)
        now == null && steady -> last
        else -> now
    }
    val currentQueue by rememberUpdatedState(openDownloadQueue)
    val currentTurnOff by rememberUpdatedState(turnOff)
    SideEffect {
        if (now?.kind?.running == true) last = now
        state.note = note
        if (note == null) state.open = false
        state.act = { kind ->
            when (kind) {
                StatusKind.Downloading, StatusKind.Paused -> currentQueue()
                StatusKind.Incognito, StatusKind.DownloadedOnly -> currentTurnOff(kind)
                else -> Unit
            }
        }
    }
    LaunchedEffect(state, reduced) {
        state.growth.chase({ to -> KasaneSprings.drop(opening = to > 0f, reduced, threshold = 0.002f) }) { if (state.open) 1f else 0f }
    }
}
