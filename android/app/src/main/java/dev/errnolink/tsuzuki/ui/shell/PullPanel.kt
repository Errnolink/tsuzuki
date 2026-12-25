package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiColors
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** How long a result that needs nobody stays. */
private const val PassingMillis = 1_600L

/** After this long nobody took the wish. */
private const val GiveUpMillis = 3_000L

/** A finger that is gone without a word from the list lets go of the page after this. */
private const val LostMillis = 120L

/** The work behind the panel and the page's own movement. There is one, whatever page is on screen. */
@Composable
internal fun PullPanelHost(state: PullPanelState, updates: LibraryUpdateStatus, showUpdates: Boolean, showSync: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updatesShown by rememberUpdatedState(showUpdates)
    val syncShown by rememberUpdatedState(showSync)
    remember(state) { state.begin(updates.run.value, SyncActivity.state.value) }
    SideEffect {
        state.earlier = updates::earlier
        state.onCancel = { sync ->
            scope.launchNonCancellable { if (sync) SyncDataJob.stop(context) else LibraryUpdateJob.cancel(context) }
        }
        state.onRetry = { ids, sync ->
            scope.launchNonCancellable {
                if (sync) SyncDataJob.startNow(context, manual = true) else LibraryUpdateJob.startNow(context, mangaIds = ids)
            }
        }
    }
    LaunchedEffect(state, updates) {
        combine(updates.run, SyncActivity.state, ::Pair).collect { (update, sync) -> state.take(update, sync, updatesShown, syncShown) }
    }
    LaunchedEffect(state, updates) {
        // Read before it is asked for: the finger is there first.
        updates.lookBack()
        snapshotFlow { state.held }.filter { it }.collect { updates.lookBack() }
    }
    LaunchedEffect(state, updates) { updates.refused.collect { state.look() } }
    LaunchedEffect(state) {
        snapshotFlow { state.pending && state.atTop() }.distinctUntilChanged().filter { it }.collect { state.showPending() }
    }
    PullMotion(state)
}

/** The page's own movement, what closes by itself, and what is said aloud. */
@Composable
internal fun PullMotion(state: PullPanelState) {
    val reduced = TsuzukiTheme.motion.reduced
    LaunchedEffect(state, reduced) { state.move(reduced) }
    LaunchedEffect(state) {
        // A finger on the panel holds it: it does not close under it.
        snapshotFlow { state.note.takeIf { state.shown && !state.held && it.kind.passing }?.kind }.collectLatest {
            if (it == null) return@collectLatest
            delay(PassingMillis)
            state.passed()
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.lookingForNothing }.collectLatest {
            if (!it) return@collectLatest
            delay(GiveUpMillis)
            state.giveUp()
        }
    }
    PullAnnouncements(state)
}

/** Says once that work has begun, how it ended and what went wrong. Counts are not read out. */
@Composable
private fun PullAnnouncements(state: PullPanelState) {
    val view = LocalView.current
    val note = state.note
    val said = if (!state.shown || note.kind == PullKind.Pull) {
        null
    } else if (note.kind == PullKind.Checking || note.kind == PullKind.Waiting) {
        stringResource(MR.strings.tsuzuki_checking_for_new_chapters)
    } else {
        listOfNotNull(note.headline(), note.under(), note.cause()).joinToString(". ")
    }
    LaunchedEffect(said) {
        @Suppress("DEPRECATION")
        if (said != null) view.announceForAccessibility(said)
    }
}

/** What stands in for the pull, for those who can't. */
@Composable
internal fun rememberPullAction(): SemanticsPropertyReceiver.() -> Unit {
    val state = LocalPullPanel.current ?: return {}
    val label = stringResource(MR.strings.action_update_library)
    return remember(state, label) {
        { customActions = listOf(CustomAccessibilityAction(label) { state.start(); true }) }
    }
}

/** How much of a header's shade over the list is left: none over an open gap. Read it in drawing only. */
internal fun PullPanelState?.shade(): Float = if (this == null) 1f else 1f - (y / 24f).coerceIn(0f, 1f)

/**
 * A page that slides down under its header with the finger and leaves a gap that tells about updates and
 * syncing. The page moves as one layer; nothing in it is measured or composed for that.
 */
@Composable
internal fun PullPage(
    /** Foot of the header, where the page's edge appears. */
    top: Dp,
    enabled: Boolean,
    /** The list on screen, which takes over what is left of a swipe that began in the gap. */
    list: ScrollableState?,
    atTop: () -> Boolean,
    onRefresh: () -> Unit,
    onOpen: (Long) -> Unit,
    state: PullPanelState? = LocalPullPanel.current,
    /** The page has a colour of its own behind the header. */
    behind: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (state == null) {
        content()
        return
    }
    val colors = TsuzukiTheme.colors
    val density = LocalDensity.current.density
    val decay = rememberSplineBasedDecay<Float>()
    val haptics by rememberUpdatedState(TsuzukiTheme.haptics)
    val canPull by rememberUpdatedState(enabled)
    val listTop by rememberUpdatedState(atTop)
    val refresh by rememberUpdatedState(onRefresh)
    val open by rememberUpdatedState(onOpen)
    val scope = rememberCoroutineScope()
    val page = remember(state) { PullOwner({ canPull && listTop() }) { refresh() } }
    DisposableEffect(state, page) {
        state.enter(page)
        onDispose { state.exit(page) }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.armed }.collect { if (it && state.isFront(page)) haptics.detent() }
    }
    val connection = remember(state, density, decay) { PullConnection(state, density, decay) { canPull } }
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                if (state.y > 0f) drawRect(lerp(colors.background, colors.gap(), (state.y / 110f).coerceAtMost(1f)))
            }
            .nestedScroll(connection)
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    connection.touched = true
                    connection.dragged = false
                    if (state.moving) {
                        state.hold()
                        // Stopping the page is all this finger did so far: it does not press what lies under it.
                        down.consume()
                    }
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                    if (!connection.dragged) {
                        connection.touched = false
                        state.release(0f)
                    } else {
                        // The list tells how fast the finger was, unless it lost it on the way.
                        scope.launch {
                            delay(LostMillis)
                            if (connection.dragged) connection.end(0f)
                        }
                    }
                }
            },
    ) {
        val out by remember(state) { derivedStateOf { state.y > 0f || state.shown } }
        if (out) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = top)
                    .scrollable(rememberScrollableState { -(list?.dispatchRawDelta(-it) ?: 0f) }, Orientation.Vertical)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                CompositionLocalProvider(LocalCoverGround provides null) {
                    PullGap(state, onOpen = {
                        state.leave()
                        open(it)
                    })
                }
            }
        }
        val edge = remember(state, density) { PageEdge(state, density) { listTop() && !behind } }
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { if (state.y > 0f) edge.shadow(this, top.toPx(), colors.isDark) }
                .graphicsLayer {
                    val y = state.y
                    translationY = y * density
                    clip = y > 0f
                    if (clip) shape = PageShape(edge.inset(top.toPx()), edge.corner())
                }
                .drawBehind { if (state.y > 0f) drawRect(colors.background) },
        ) { CompositionLocalProvider(LocalPulledPage provides state, content = content) }
    }
}

/** The gap over the page this stands in, for what the page declares for its header; null outside of a [PullPage]. */
internal val LocalPulledPage = staticCompositionLocalOf<PullPanelState?> { null }

private class PageEdge(private val state: PullPanelState, private val density: Float, private val clear: () -> Boolean) {
    fun corner() = minOf(28f, state.y / 2f) * density

    /** A page that has been scrolled shows rows behind the header, or it has a colour there; they leave with the first bit of the way and not at once. */
    fun inset(top: Float) = if (clear()) top else top * (state.y / 24f).coerceAtMost(1f)

    fun shadow(scope: DrawScope, top: Float, dark: Boolean) = with(scope) {
        val at = inset(top) + state.y * density
        val strength = (state.y / 40f).coerceAtMost(1f) * if (dark) 0.035f else 0.012f
        for (step in 1..5) {
            val spread = step * 1.6f * density
            drawRoundRect(
                Color.Black.copy(alpha = strength), Offset(-spread / 2, at - spread), Size(size.width + spread, corner() * 2 + spread * 2),
                CornerRadius(corner() + spread),
            )
        }
    }
}

/** Round at the top, and past the foot of the screen at the bottom. */
private data class PageShape(val top: Float, val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(0f, top, size.width, size.height + corner * 2, CornerRadius(corner)))
}

/** The ground behind the page: the wallpaper's hue, deep in the dark and pale in the light. */
internal fun TsuzukiColors.gap(): Color {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(accent.toArgb(), it) }
    return if (isDark) {
        Color.hsv(hsv[0], (hsv[1] * 1.9f).coerceAtMost(0.52f), 0.22f)
    } else {
        Color.hsv(hsv[0], (hsv[1] * 0.3f).coerceAtMost(0.16f), 0.94f)
    }
}

private class PullConnection(
    private val state: PullPanelState,
    private val density: Float,
    private val decay: DecayAnimationSpec<Float>,
    private val enabled: () -> Boolean,
) : NestedScrollConnection {
    /** A finger is on the page. A wheel or a screen reader scrolls without one and can't let go of the page. */
    var touched = false

    /** That finger has moved the page. */
    var dragged = false

    private fun drag(delta: Float): Offset {
        dragged = true
        return Offset(0f, state.drag(delta / density) * density)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset = when {
        source != NestedScrollSource.UserInput || state.y <= 0f -> Offset.Zero
        !touched -> Offset.Zero.also { if (available.y < 0f) state.leave() }
        available.y < 0f || available.y > 0f && state.held -> drag(available.y)
        else -> Offset.Zero
    }

    // What a fling has left over at the top is no pull.
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (touched && source == NestedScrollSource.UserInput && available.y > 0f && (state.y > 0f || enabled())) drag(available.y) else Offset.Zero

    fun end(speed: Float): Boolean {
        touched = false
        dragged = false
        return state.release(speed)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val had = state.held
        val speed = available.y / density
        val closes = end(speed) && speed < 0f
        if (!had || state.y <= 0f) return Velocity.Zero
        val left = if (closes) state.flingShut(speed, decay) else 0f
        return Velocity(0f, available.y - left * density)
    }
}

/** For the ring, which turns as long as it is on screen. */
@Composable
internal fun rememberTurning(still: Boolean): () -> Float {
    if (still) return { 0f }
    val turning = remember { Animatable(0f) }
    LaunchedEffect(Unit) { turning.animateTo(1f, infiniteRepeatable(tween(1_540, easing = LinearEasing), RepeatMode.Restart)) }
    return turning::value
}
