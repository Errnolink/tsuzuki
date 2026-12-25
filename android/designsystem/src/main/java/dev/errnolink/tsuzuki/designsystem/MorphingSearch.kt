package dev.errnolink.tsuzuki.designsystem

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlin.math.roundToInt

/* Kasane search (kasane/src/js/components.js `search`, tab-bar.css `.is-searching`, Voice Memos
   bottom field): the search circle widens into the field. It stays a capsule the whole way; its
   edges travel on the critically damped navigation curve (iOS .smooth, response .42 s, no
   overshoot, no stretch), the magnifier rides at the field's leading edge, the trigger folds away,
   the placeholder fades in and the close scales in from .6. Close is the same motion reversed.
   The field itself is a glass capsule (the same material and rim as the bar and the circles); the
   shell hosts it at the bottom of the screen on tab roots (the floating tab bar's trailing circle
   pours into it while the bar fades away) and in the top row on pushed pages; the bottom row
   rides the keyboard on the IME insets. */

@Stable
class MorphingSearchState internal constructor(open: Boolean = false) {
    var expanded by mutableStateOf(open)
        private set

    internal val progress = Animatable(if (open) 1f else 0f, visibilityThreshold = 0.001f)

    /** How far the field is on its way: 0 in its trigger, 1 in its place. */
    val flown: Float get() = progress.value.coerceIn(0f, 1f)

    /** Flight progress 0..1 (it overshoots past 1 while the field lands); safe to read in composition. */
    val flightProgress: Float
        get() = progress.value

    /** The trigger's cover/re-form lifecycle, shared with menus. */
    internal val source = MenuMorphSource()

    /** Search button bounds in window coordinates, captured by [MorphingSearchButton]. */
    internal var sourceBounds by mutableStateOf<Rect?>(null)

    /** The page was left with the field open: it comes back as it was, without the keyboard. */
    internal var rested = false
        private set

    fun expand() {
        rested = false
        expanded = true
    }

    fun rest() {
        rested = true
    }

    /** Closed at once, for a page nobody sees. */
    suspend fun shut() {
        expanded = false
        progress.snapTo(0f)
        source.reveal(wobble = false)
    }

    fun collapse() {
        expanded = false
    }
}

@Composable
fun rememberMorphingSearchState(): MorphingSearchState = rememberSaveable(saver = OpenSearchSaver) { MorphingSearchState() }

/** An open field is still open after the screen was turned. */
private val OpenSearchSaver = Saver<MorphingSearchState, Boolean>({ it.expanded }, { MorphingSearchState(open = it) })

/* ---- flight geometry (pure; behaviour tests in MorphingSearchTest) ---- */

data class SearchMorphFrame(
    val rect: Rect,
    val cornerRadius: Float,
    /** Placeholder, text and trailing slot. */
    val contentAlpha: Float,
)

/**
 * Placeholder, text and trailing slot: they arrive over the second half of the opening and drain
 * across the close — later than the old first-fifth drain, so the field keeps its text while the
 * shape is still visibly there (MOT-05), and still leaves earlier than it arrives.
 */
fun searchContentAlpha(progress: Float, opening: Boolean): Float {
    val t = progress.coerceIn(0f, 1f)
    return if (opening) smoothstep(0.35f, 0.85f, t) else smoothstep(0.4f, 1f, t)
}

/**
 * One frame of the circle→field flight. Both edges travel together from the circle to the field;
 * the shape is always a capsule (the radius is half the interpolated height). The text fades in
 * over the second half of the opening and drains across the close.
 */
fun searchMorphFrame(progress: Float, opening: Boolean, from: Rect, to: Rect): SearchMorphFrame {
    val t = progress.coerceIn(0f, 1f)
    val rect = Rect(
        left = from.left + (to.left - from.left) * t,
        top = from.top + (to.top - from.top) * t,
        right = from.right + (to.right - from.right) * t,
        bottom = from.bottom + (to.bottom - from.bottom) * t,
    )
    return SearchMorphFrame(
        rect = rect,
        cornerRadius = minOf(rect.width, rect.height).coerceAtLeast(0f) / 2f,
        contentAlpha = searchContentAlpha(t, opening),
    )
}

internal fun searchFlightIconOffsetPx(
    fromWidthPx: Float,
    iconSizePx: Float,
    fieldLeadingStartPx: Float,
    progress: Float,
): Float {
    val t = progress.coerceIn(0f, 1f)
    val circleOffset = (fromWidthPx - iconSizePx) / 2f
    return circleOffset + (fieldLeadingStartPx - circleOffset) * t
}

enum class SearchCloseAction { Clear, Close }

/** Kasane's close button: clears the text when there is text, closes only when empty. */
fun searchCloseAction(hasText: Boolean): SearchCloseAction =
    if (hasText) SearchCloseAction.Clear else SearchCloseAction.Close

/* ---- pieces ---- */

/**
 * The search circle: the trigger that captures its window bounds as the flight origin, hides under
 * the flying drop, and re-forms out of it when the drain-back lands (focus returns with it). The
 * shell puts it in the tab bar's trailing slot, in the nav rail, and at the bottom trailing corner
 * of pushed pages.
 */
@Composable
fun MorphingSearchButton(
    state: MorphingSearchState,
    glass: GlassContext?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val colors = TsuzukiTheme.colors
    val resolvedDescription = contentDescription ?: LocalTsuzukiComponentLabels.current.search
    val focusRequester = remember { FocusRequester() }
    // The circle's last laid-out bounds. The tab bar hands this button another tab's search state
    // on every tab switch without moving, so a state can arrive after the layout callbacks that
    // would give it bounds; the tap supplies them.
    var restBounds by remember { mutableStateOf<Rect?>(null) }
    Box(
        modifier
            .onGloballyPositioned {
                val bounds = it.boundsInWindow()
                restBounds = bounds
                if (!state.source.covered && state.progress.value <= 0.001f) {
                    if (!bounds.isEmpty) state.sourceBounds = bounds
                }
            }
            .menuMorphSource(state.source)
            .pressScale(interaction),
    ) {
        ControlSurface(glass, Modifier.matchParentSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(focusRequester)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = resolvedDescription,
                        onClick = {
                            restBounds?.takeIf { !it.isEmpty }?.let { state.sourceBounds = it }
                            state.expand()
                        },
                    )
                    .semantics { this.contentDescription = resolvedDescription },
                contentAlignment = Alignment.Center,
            ) {
                TsuzukiIcon(TsuzukiIcons.Search, null, Modifier.size(TsuzukiSize.icon), tint = colors.text)
            }
        }
    }
    // Focus returns to the search button when the drop lands back (Kasane: focus on close).
    LaunchedEffect(state.source.reformTick) {
        if (state.source.reformTick > 0) focusRequester.requestFocus()
    }
}

/**
 * The magnifier of a trigger that draws the rest of itself, as the rail does with its label: it is
 * where the field takes off and lands. The trigger calls [MorphingSearchState.expand].
 */
@Composable
fun MorphingSearchIcon(state: MorphingSearchState, focus: FocusRequester, modifier: Modifier = Modifier) {
    var restBounds by remember { mutableStateOf<Rect?>(null) }
    Box(
        modifier
            .onGloballyPositioned {
                val bounds = it.boundsInWindow()
                restBounds = bounds
                if (!state.source.covered && state.progress.value <= 0.001f && !bounds.isEmpty) state.sourceBounds = bounds
            }
            .menuMorphSource(state.source),
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiIcon(TsuzukiIcons.Search, null, Modifier.size(TsuzukiSize.icon), tint = TsuzukiTheme.colors.text)
    }
    // Another tab's search takes over this place without a new layout.
    LaunchedEffect(state) { if (state.sourceBounds == null) state.sourceBounds = restBounds?.takeIf { !it.isEmpty } }
    LaunchedEffect(state.source.reformTick) { if (state.source.reformTick > 0) focus.requestFocus() }
}

/**
 * The flying field. The host positions it: [targetRect] is where the field lands, in the host's own
 * pixel coordinates; [hostOrigin] is the host's window position, used to map the trigger's bounds
 * into the same space. Drives the flight spring, the predictive-back scrub, the keyboard, and the
 * trigger's cover/re-form lifecycle. The top row used it between the actions and the title; the
 * shell's bottom dock uses it for the bottom field, where the close sits in its own glass circle
 * beside the field ([inlineClose] = false keeps the field's inline × out).
 */
@Composable
fun MorphingSearchOverlay(
    search: TopBarSearch,
    glass: GlassContext?,
    targetRect: Rect,
    hostOrigin: Offset,
    modifier: Modifier = Modifier,
    inlineClose: Boolean = true,
    /** False while its page is on the way out or in: the field is only drawn, Back and the keyboard are not its own. */
    live: Boolean = true,
) {
    val room = targetRect
    // Without its own × the field stands beside the close circle and keeps the room it was given.
    val widest = if (inlineClose) with(LocalDensity.current) { SearchFieldMaxWidth.toPx() } else Float.MAX_VALUE
    // A little more room than that is filled too: a narrow rest at both ends would only look out of line.
    val fills = room.width <= widest + with(LocalDensity.current) { 120.dp.toPx() }
    @Suppress("NAME_SHADOWING")
    val targetRect = if (fills) room else Rect(room.center.x - widest / 2, room.top, room.center.x + widest / 2, room.bottom)
    val state = search.state
    val reduced = TsuzukiTheme.motion.reduced
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val fieldFocus = remember { FocusRequester() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    fun close() {
        keyboard?.hide()
        // Sites clear their query state (Kasane clears the input on search(false)); the collapse
        // then runs the drain-back flight from wherever it is.
        search.onClose?.invoke()
        state.collapse()
    }

    val opening = state.expanded
    // Keyed on the state: the bottom dock keeps this overlay composed across a tab switch and hands
    // it the next tab's search, which has to gate its own flight.
    val composing by remember(state) { derivedStateOf { state.progress.value > 0.001f || state.source.covered } }

    // The flight: both ways on Kasane's critically damped navigation curve; reverses from wherever it is.
    // The circle is hidden while the capsule holds its place and comes back the moment it lands home.
    LaunchedEffect(state.expanded, reduced) {
        if (state.expanded) {
            // Kasane `is-searching`: the bar holds its full expanded shape while the field is up,
            // so the close flight returns the complete bar — labels included — from its first
            // frame (N17) instead of the collapsed icon-only circle.
            glass?.searchActive = true
            glass?.expandNavigation()
            state.source.hide()
            state.progress.animateTo(1f, if (reduced) snap() else KasaneSprings.searchFlight<Float>())
        } else {
            // Same spring both ways (review, beta 9: the open felt slow and the back close abrupt).
            // Critically damped, so the drain never dips below the circle's own frame.
            state.progress.animateTo(0f, if (reduced) snap() else KasaneSprings.searchFlight<Float>())
            state.source.reveal(wobble = false)
            glass?.searchActive = false
        }
    }
    DisposableEffect(state, glass) {
        onDispose {
            glass?.searchActive = false
            if (state.source.covered) state.source.reveal(wobble = false)
            keyboard?.hide()
        }
    }

    // Focus the field once the flight actually mounts it (MOT-05): caret and keyboard lead the
    // shape, and the field rides the IME's animated inset to its landing spot. Drop them on close.
    // Requesting before `composing` flips would hit an unattached FocusRequester and lose focus.
    val typed = remember { booleanArrayOf(false) }
    LaunchedEffect(state.expanded, composing) {
        if (state.expanded && composing) {
            if (state.rested) return@LaunchedEffect
            typed[0] = true
            fieldFocus.requestFocus()
            keyboard?.show()
        } else if (!state.expanded && typed[0]) {
            // Only what the field took: a field that was never open leaves the page its focus.
            typed[0] = false
            keyboard?.hide()
            focusManager.clearFocus(force = true)
        }
    }

    // Predictive back scrubs the flight home; a cancel opens it again from where it stopped.
    // Reduced motion skips the scrub but back still closes the field, not the screen.
    PredictiveBackHandler(enabled = state.expanded && live) { events ->
        if (reduced) {
            events.collect()
            close()
            return@PredictiveBackHandler
        }
        var sought = false
        try {
            events.collect { event ->
                sought = true
                state.progress.snapTo((1f - event.progress).coerceIn(0f, 1f))
            }
        } catch (e: CancellationException) {
            if (sought) state.progress.animateTo(1f, KasaneSprings.searchFlight<Float>())
            throw e
        }
        close()
    }

    val captured = state.sourceBounds
    val degraded = captured == null || captured.isEmpty
    val from = if (degraded) {
        targetRect
    } else {
        Rect(
            captured.left - hostOrigin.x,
            captured.top - hostOrigin.y,
            captured.right - hostOrigin.x,
            captured.bottom - hostOrigin.y,
        )
    }
    // WP6.3: composition only gates on the flight threshold; the frame itself is computed in the
    // layout/draw phases from the progress read there, so the flight never recomposes per frame.
    // The capsule stays until the trigger is revealed: dropping it at the threshold while the
    // trigger was still covered left one or more frames with no circle at all (beta 9 flicker).
    if (!composing) return

    val targetWidth = targetRect.width.roundToInt().coerceAtLeast(1)
    // The capsule stays a pill (half its minimum side) on every drawn frame.
    // The host hands us its full area; the capsule is placed inside it at the frame's rect. (Sizing the
    // overlay itself to the rect made Compose centre it inside the host's fixed constraints.)
    Box(modifier) {
    GlassSurface(
        context = glass,
        shape = SearchFlightShape,
        material = GlassMaterial.Thick,
        // The rects are counted from the left in every language.
        modifier = Modifier
            .align(AbsoluteAlignment.TopLeft)
            .layout { measurable, _ ->
                val frame = searchMorphFrame(state.progress.value, opening, from, targetRect)
                val w = frame.rect.width.roundToInt().coerceAtLeast(1)
                val h = frame.rect.height.roundToInt().coerceAtLeast(1)
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) {
                    placeable.place(frame.rect.left.roundToInt(), frame.rect.top.roundToInt())
                }
            }
            .then(
                if (degraded) {
                    Modifier.background(TsuzukiTheme.colors.elevated, SearchFlightShape)
                } else {
                    Modifier
                },
            ),
    ) {
        Box(Modifier.matchParentSize().searchGround(SearchFlightShape) { state.flown })
        // The magnifier rides the leading edge the whole way; the field's own icon takes over as the
        // text arrives.
        TsuzukiIcon(
            TsuzukiIcons.Search,
            null,
            Modifier
                .align(Alignment.CenterStart)
                .graphicsLayer {
                    translationX = (if (rtl) -1f else 1f) * searchFlightIconOffsetPx(
                        fromWidthPx = from.width,
                        iconSizePx = 22.dp.toPx(),
                        fieldLeadingStartPx = 14.dp.toPx(),
                        progress = state.progress.value,
                    )
                    alpha = 1f - searchContentAlpha(state.progress.value, opening)
                }
                .size(22.dp),
            tint = TsuzukiTheme.colors.text,
        )
        // The field is laid out once at its landed width and revealed by the growing capsule, so
        // nothing inside reflows while it flies.
        Box(
            Modifier
                .graphicsLayer { alpha = searchContentAlpha(state.progress.value, opening) }
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(Constraints.fixed(targetWidth, constraints.maxHeight))
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(IntOffset.Zero) }
                },
        ) {
            GlassSearchField(
                search = search,
                // Composed only while the capsule is visible (the gate above), so the text stays
                // live while the IME hides on close — disabling it greys the draining field (MOT-05).
                enabled = true,
                focusRequester = fieldFocus,
                close = if (inlineClose) ({ close() }) else null,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    }
}

/** Material's widest search bar. A longer one draws the eye away from the results under it. */
val SearchFieldMaxWidth = 720.dp

/** The flying capsule's outline; computes capsule corner radius directly from the drawn size. */
private object SearchFlightShape : RoundedRectShape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(
            RoundRect(
                rect = Rect(0f, 0f, size.width, size.height),
                cornerRadius = CornerRadius(minOf(size.width, size.height).coerceAtLeast(0f) / 2f),
            ),
        )
}

/** Leaves a little of the glass to see over covers. */
private const val SearchGroundAlpha = 0.85f

/**
 * What an open field and its × stand on in the light: the tone of the grouped rows and the fine edge
 * of the theme, because pale glass is lost on a pale page. The edge also keeps them apart from rows
 * that scroll under them. It comes and goes with the flight, [shown] 0..1; in the dark there is none.
 */
@Composable
fun Modifier.searchGround(shape: Shape, shown: () -> Float): Modifier {
    val colors = TsuzukiTheme.colors
    if (colors.isDark) return this
    return drawWithCache {
        val edge = TsuzukiSpacing.hairline.toPx()
        val whole = shape.createOutline(size, layoutDirection, this)
        val inner = shape.createOutline(
            Size((size.width - edge).coerceAtLeast(0f), (size.height - edge).coerceAtLeast(0f)),
            layoutDirection,
            this,
        )
        onDrawBehind {
            val alpha = shown().coerceIn(0f, 1f)
            if (alpha == 0f) return@onDrawBehind
            drawOutline(whole, colors.grouped, alpha = alpha * SearchGroundAlpha)
            translate(edge / 2f, edge / 2f) { drawOutline(inner, colors.separator, alpha = alpha, style = Stroke(edge)) }
        }
    }
}

/**
 * The landed field's content: glass-native (the flying [GlassSurface] is the field; no Material
 * filled surface). Text and placeholder colours come from roles. The inline × follows Kasane's
 * close rule when [close] is set (clears with text, closes when empty); with no [close] it only
 * clears. Echoes of the field's own edits are dropped so a trailing caller value never moves the
 * cursor; outside changes (a programmatic clear, a restore) replace the draft.
 */
@Composable
private fun GlassSearchField(
    search: TopBarSearch,
    enabled: Boolean,
    focusRequester: FocusRequester,
    close: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    SearchFieldCore(
        query = search.query,
        onQueryChange = search.onQueryChange,
        onSearch = search.onSearch,
        placeholder = search.placeholder,
        enabled = enabled,
        iconTint = TsuzukiTheme.colors.secondary,
        modifier = modifier.padding(start = 14.dp, end = 6.dp),
        focusRequester = focusRequester,
        onClose = close,
        fieldPadding = PaddingValues(0.dp),
        trailing = search.trailing,
        trailingAfterClear = false,
        clearInside = !search.replacesHeader,
    )
}
