package dev.errnolink.tsuzuki.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.ListChecks
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import dev.errnolink.tsuzuki.ui.details.FoldAction
import dev.errnolink.tsuzuki.ui.details.FoldActionSegment
import dev.errnolink.tsuzuki.ui.details.FoldingContinue
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** One thing that can be done with what is chosen. */
class SelectionAction(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    /** Red, and at the end of the menu. */
    val removes: Boolean = false,
    /** A choice to make first, such as how many chapters; [onClick] is then unused. */
    val choices: List<PullDownAction>? = null,
    val onClick: () -> Unit = {},
)

/**
 * Choosing several items, the same on every page. The header counts them between a way out and "Select all"
 * ([DeclareShellTop]); [SelectionBar] stands in the place of the tab bar with [main] in words, [beside] as
 * icons and a menu with [more], the inverse, and what removes at its end. A page hands over null while nothing is being chosen.
 */
@Immutable
class SelectionView(
    val count: Int,
    val main: SelectionAction,
    val beside: List<SelectionAction> = emptyList(),
    val more: List<SelectionAction> = emptyList(),
    val onSelectAll: () -> Unit,
    val onInvert: () -> Unit,
    val onEnd: () -> Unit,
)

/** The header of a page where items are chosen; its number changes without the header moving. */
internal object SelectionHeader

/** "Select all", in words. */
@Composable
internal fun selectAllAction(onClick: () -> Unit): ShellTopAction {
    val label = stringResource(MR.strings.action_select_all)
    val style = selectAllStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val words = remember(label, style, density) { with(density) { measurer.measure(label, style, maxLines = 1).size.width.toDp() } }
    return ShellTopAction(label, TsuzukiIcons.ListChecks, onClick, wide = (words + 33.dp).coerceIn(48.dp, MostSelectAll))
}

/** As high as the row lets its text grow. */
@Composable
internal fun selectAllStyle() = TsuzukiTheme.typography.subhead.let { style ->
    val scale = LocalDensity.current.fontScale
    style.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = style.fontSize * (minOf(scale, 1.3f) / scale),
        lineHeight = style.lineHeight * (minOf(scale, 1.3f) / scale),
    )
}

private val MostSelectAll = 168.dp

/** The foot that a page keeps free: the tab bar's, or the row of actions while items are chosen. */
@Composable
internal fun selectionClearance(selection: SelectionView?, bar: Dp): Dp = shellBottomPadding().let { if (selection != null) maxOf(it, bar) else it }

/**
 * The actions for what is chosen, as the joined row of the title page, where the tab bar stands otherwise.
 * It comes and goes on the tab bar's spring, and fades with reduced motion.
 */
@Composable
internal fun SelectionBar(
    selection: SelectionView?,
    glass: GlassContext?,
    modifier: Modifier = Modifier,
    onHeight: (Dp) -> Unit = {},
) {
    // On its way out it still says what it did, also when nothing is chosen any more.
    var last by remember { mutableStateOf(selection) }
    val shown = selection ?: last
    SideEffect { if (selection != null) last = selection }
    BackHandler(selection != null) { selection?.onEnd?.invoke() }
    val reduced = TsuzukiTheme.motion.reduced
    val up = remember { Animatable(if (selection != null) 1f else 0f) }
    LaunchedEffect(selection != null, reduced) {
        up.animateTo(if (selection != null) 1f else 0f, if (reduced) M3Motion.reducedFade() else KasaneSprings.nav(false))
        if (selection == null) last = null
    }
    if (shown == null) return
    val density = LocalDensity.current
    val live = selection != null
    Box(
        modifier
            .onSizeChanged { onHeight(with(density) { it.height.toDp() }) }
            .graphicsLayer {
                if (reduced) alpha = up.value.coerceIn(0f, 1f) else translationY = size.height * (1f - up.value)
            }
            .then(if (live) Modifier else Modifier.inert())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = ShellBottomBarChrome.HorizontalPadding, vertical = 8.dp)
            .widthIn(max = ShellBottomBarChrome.MaxWidth),
    ) {
        GlassSurface(glass, Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), material = GlassMaterial.Thick) {
            SelectionRow(shown, Modifier.padding(4.dp))
        }
    }
}

@Composable
private fun SelectionRow(selection: SelectionView, modifier: Modifier) {
    val colors = TsuzukiTheme.colors
    val main = selection.main
    val invert = stringResource(MR.strings.tsuzuki_invert_selection)
    val moreLabel = stringResource(MR.strings.tsuzuki_more_actions)
    val (removing, keeping) = selection.more.partition { it.removes }
    val rows = keeping.map { it.row(0) } +
        PullDownAction(invert, icon = TsuzukiIcons.ListChecks, group = 1, onClick = selection.onInvert) +
        removing.map { it.row(2) }
    FoldingContinue(
        title = main.label,
        spoken = main.label,
        onContinue = main.onClick,
        actions = selection.beside.mapIndexed { index, action ->
            // By place: a bookmark that turns into its opposite stays the same button.
            FoldAction(index) { place ->
                var open by remember { mutableStateOf(false) }
                val source = rememberMenuMorphSource()
                Box(Modifier.menuMorphSource(source)) {
                    FoldActionSegment(place, action.icon, action.label, { if (action.choices != null) open = true else action.onClick() }, enabled = action.enabled)
                    action.choices?.let { PullDownMenu(open, { open = false }, it, paneTitle = action.label, morphSource = source) }
                }
            }
        } + FoldAction("more") { place ->
            var open by remember { mutableStateOf(false) }
            val source = rememberMenuMorphSource()
            Box(Modifier.menuMorphSource(source)) {
                FoldActionSegment(place, TsuzukiIcons.Ellipsis, moreLabel, { open = true })
                PullDownMenu(open, { open = false }, rows, paneTitle = moreLabel, morphSource = source)
            }
        },
        enabled = main.enabled,
        color = { if (main.removes) colors.destructive else colors.accent },
        unknown = "",
        fold = NoFold,
        onWhole = {},
        icon = main.icon,
        modifier = modifier,
        folds = false,
        // As quiet as the buttons beside it.
        restFill = colors.accent.copy(alpha = if (colors.text.luminance() > 0.5f) 0.18f else 0.13f),
    )
}

private val NoFold = JoinedFold("", "")

private fun SelectionAction.row(group: Int) =
    PullDownAction(label, enabled = enabled, icon = icon, group = group, destructive = removes, submenu = choices, onClick = onClick)

/** Seen, but neither touched nor read out. */
internal fun Modifier.inert(): Modifier = clearAndSetSemantics { }.pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

/** Filters and tabs above the items stay in their place while items are chosen, so no cover moves away from the finger; they rest. */
@Composable
internal fun Modifier.restsWhile(selecting: Boolean): Modifier {
    val light by animateFloatAsState(if (selecting) 0.38f else 1f, if (TsuzukiTheme.motion.reduced) snap() else tween(M3Motion.Short4), label = "resting row")
    return alpha(light).then(if (selecting) Modifier.inert() else Modifier)
}

/**
 * What choosing does to a cover: a chosen one gets an outline in the accent and a filled tick, the others go a little darker.
 * Lies over the whole cover and takes no touch, so a tap anywhere chooses it.
 */
@Composable
internal fun BoxScope.CoverChoice(selecting: Boolean, selected: Boolean, shape: Shape = coverShape()) {
    val spec = if (TsuzukiTheme.motion.reduced) snap<Float>() else tween(M3Motion.Short4, easing = M3Motion.Standard)
    val dark by animateFloatAsState(if (selecting && !selected) ChoiceShade else 0f, spec, label = "cover shade")
    val line by animateFloatAsState(if (selected) 1f else 0f, spec, label = "cover outline")
    if (selecting || dark > 0f || line > 0f) {
        val accent = TsuzukiTheme.colors.accent
        Box(
            Modifier.matchParentSize()
                .then(if (selecting) Modifier.semantics { this.selected = selected } else Modifier)
                .drawWithCache {
                    val edge = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
                    onDrawBehind {
                        if (dark > 0f) drawPath(edge, Color.Black.copy(alpha = dark))
                        // Half of the line falls outside and is cut, so it follows the corner exactly.
                        if (line > 0f) clipPath(edge) { drawPath(edge, accent.copy(alpha = line), style = Stroke(ChoiceLine.toPx() * 2)) }
                    }
                },
        )
        if (selected) SelectionMark(true, Modifier.align(Alignment.TopStart).padding(8.dp), size = 24.dp)
    }
}

private const val ChoiceShade = 0.32f
private val ChoiceLine = 3.dp

/** The view of the pages that add to the library: Browse, the searches, source feeds, follows and recommendations. */
@Composable
internal fun librarySelection(
    count: Int,
    running: Boolean,
    onAdd: () -> Unit,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onEnd: () -> Unit,
    beside: List<SelectionAction> = emptyList(),
): SelectionView = SelectionView(
    count = count,
    main = SelectionAction(stringResource(MR.strings.add_to_library), TsuzukiIcons.Bookmark, enabled = count > 0 && !running, onClick = onAdd),
    beside = beside,
    onSelectAll = onSelectAll,
    onInvert = onInvert,
    onEnd = onEnd,
)

@Composable
internal fun selectedWords(count: Int): String = pluralStringResource(MR.plurals.tsuzuki_n_selected, count, count)
