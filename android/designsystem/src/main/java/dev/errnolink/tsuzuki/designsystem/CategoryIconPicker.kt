package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Sizes of the picker that the page needs to make room for it. */
object CategoryIconPickerSize {
    /** Between the row and the picker, and between the picker and what it must not touch. */
    val gap: Dp = 5.dp
    val margin: Dp = 8.dp

    /** Cuts into the seventh row of icons, which says that there are more. */
    val height: Dp = 428.dp

    /** The search field and one row of icons. The page gives up its own row before the picker gets lower than this. */
    val leastHeight: Dp = 134.dp

    internal val width: Dp = 300.dp
}

private val PickerCorner = 28.dp
private val PickerSide = 14.dp
private val PickerTop = 12.dp
private val PickerField = 48.dp
private val PickerCell = 48.dp
private val PickerCellGap = 8.dp
private const val PickerColumns = 5

/**
 * The icons a category can carry, under the row at [row] in its window and at the row's leading edge. It never reaches
 * under the keyboard. The page scrolls the row up where there is little room below it.
 *
 * [chosen] is the stored name. A touch on an icon reports its name; the one that is chosen already only closes.
 */
@Composable
fun CategoryIconPicker(
    expanded: Boolean,
    chosen: String?,
    row: () -> Rect?,
    title: String,
    searchLabel: String,
    noMatch: @Composable (String) -> String,
    onPick: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var mounted by remember { mutableStateOf(expanded) }
    if (expanded) mounted = true
    if (!mounted) return
    val reduced = TsuzukiTheme.motion.reduced
    val progress = remember { Animatable(0f) }
    LaunchedEffect(expanded, reduced) {
        if (expanded) {
            progress.animateTo(1f, if (reduced) tween(FadeMillis) else KasaneSprings.fastSpatial(false))
        } else {
            progress.animateTo(0f, tween(FadeMillis))
            mounted = false
        }
    }
    val dismiss by rememberUpdatedState(onDismissRequest)
    val open by rememberUpdatedState(expanded)
    val glass = LocalGlassContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    MenuLayerOverlay(onDismissRequest = { dismiss() }, dismissOnBackPress = expanded) {
        // Beside the picker: a touch closes it and goes no further.
        if (expanded) {
            Layout(
                {},
                Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        dismiss()
                    }
                },
            ) { _, room -> layout(room.maxWidth, room.maxHeight) {} }
        }
        val kept = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val covered = kept.union(WindowInsets.ime)
        Layout(
            content = {
                PickerPanel(
                    chosen = chosen,
                    title = title,
                    searchLabel = searchLabel,
                    noMatch = noMatch,
                    glass = glass,
                    modifier = Modifier.graphicsLayer {
                        val at = progress.value
                        alpha = at.coerceIn(0f, 1f)
                        if (!reduced) {
                            transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0f)
                            scaleX = 0.9f + 0.1f * at
                            scaleY = scaleX
                        }
                    },
                    onPick = { icon ->
                        if (open) {
                            if (icon.name != CategoryIcons.of(chosen).name) onPick(icon.name)
                            dismiss()
                        }
                    },
                )
            },
        ) { parts, room ->
            val place = pickerPlace(
                row = row() ?: Rect.Zero,
                window = room.maxWidth to room.maxHeight,
                top = kept.getTop(this),
                bottom = covered.getBottom(this),
                left = kept.getLeft(this, layoutDirection),
                right = kept.getRight(this, layoutDirection),
                rtl = rtl,
            )
            val panel = parts.single().measure(Constraints.fixedWidth(place.width).copy(maxHeight = place.maxHeight))
            layout(room.maxWidth, room.maxHeight) {
                // Where even the least height has no room below the row, it moves up over the row.
                if (row() != null) panel.place(place.x, minOf(place.y, place.limit - panel.height).coerceAtLeast(place.top))
            }
        }
    }
}

internal class PickerPlace(val x: Int, val y: Int, val width: Int, val maxHeight: Int, val top: Int, val limit: Int)

/** Where the picker stands. [bottom] is the keyboard or the system's bar, whichever is higher; the picker ends above it. */
internal fun Density.pickerPlace(
    row: Rect,
    window: Pair<Int, Int>,
    top: Int,
    bottom: Int,
    left: Int,
    right: Int,
    rtl: Boolean,
): PickerPlace {
    val margin = CategoryIconPickerSize.margin.roundToPx()
    val inset = 12.dp.toPx()
    val from = left + margin
    val to = window.first - right - margin
    val width = minOf(CategoryIconPickerSize.width.roundToPx(), to - from).coerceAtLeast(0)
    val x = (if (rtl) row.right - inset - width else row.left + inset).roundToInt().coerceIn(from, maxOf(from, to - width))
    val y = (row.bottom + CategoryIconPickerSize.gap.toPx()).roundToInt()
    val ceiling = top + margin
    val limit = (window.second - bottom - margin).coerceAtLeast(ceiling)
    val least = minOf(CategoryIconPickerSize.leastHeight.roundToPx(), limit - ceiling)
    val height = (limit - y).coerceIn(least, maxOf(least, CategoryIconPickerSize.height.roundToPx()))
    return PickerPlace(x, y, width, height, ceiling, limit)
}

@Composable
private fun PickerPanel(
    chosen: String?,
    title: String,
    searchLabel: String,
    noMatch: @Composable (String) -> String,
    glass: GlassContext?,
    modifier: Modifier,
    onPick: (CategoryIcon) -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(query) { CategoryIcons.search(query) }
    val current = CategoryIcons.of(chosen)
    // Opens where the chosen icon is seen, with the row before it.
    val grid = rememberLazyGridState(
        remember { CategoryIcons.all.indexOf(current).let { if (it < PickerColumns * 6) 0 else it - it % PickerColumns - PickerColumns } },
    )
    LaunchedEffect(shown) { if (query.isNotEmpty()) grid.scrollToItem(0) }
    val shape = RoundedCornerShape(PickerCorner)
    GlassSurface(
        glass,
        modifier.shadow(12.dp, shape, ambientColor = PickerShadow, spotColor = PickerShadow).semantics { paneTitle = title },
        shape = shape,
        // The names and counts of the rows behind it would show through between the icons.
        material = GlassMaterial.Dense,
    ) {
        // The rows below have the tone of the glass, and the picker has to stand out from them.
        val lift = if (colors.isDark) colors.text.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.65f)
        Column(Modifier.background(lift).pointerInput(Unit) { detectTapGestures {} }.padding(top = PickerTop)) {
            SearchFieldCore(
                query = query,
                onQueryChange = { query = it },
                onSearch = null,
                placeholder = searchLabel,
                enabled = true,
                iconTint = colors.secondary,
                modifier = Modifier
                    .padding(horizontal = PickerSide)
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(colors.text.copy(alpha = if (colors.isDark) 0.1f else 0.06f))
                    .heightIn(min = PickerField)
                    .padding(start = 16.dp),
                fieldPadding = PaddingValues(vertical = 10.dp),
                clearInside = false,
                trailing = {
                    if (query.isNotEmpty()) {
                        PlainIconButton(LocalTsuzukiComponentLabels.current.clearSearch, { query = "" }) {
                            TsuzukiIcon(TsuzukiIcons.X, null, Modifier.size(20.dp), tint = colors.secondary)
                        }
                    }
                },
            )
            if (shown.isEmpty()) {
                TsuzukiText(
                    noMatch(query.trim()),
                    Modifier.fillMaxWidth().padding(horizontal = PickerSide, vertical = 26.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = TsuzukiTheme.typography.body.copy(textAlign = TextAlign.Center),
                    color = colors.secondary,
                )
            } else {
                LazyVerticalGrid(
                    GridCells.Fixed(PickerColumns),
                    Modifier.padding(top = 2.dp).keyboardStartsHere(yields = true).selectableGroup(),
                    state = grid,
                    contentPadding = PaddingValues(start = PickerSide, top = PickerCellGap, end = PickerSide, bottom = PickerTop),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(PickerCellGap),
                ) {
                    items(shown, key = { it.name }) { icon ->
                        PickerCell(icon, icon.name == current.name) {
                            focus.clearFocus()
                            onPick(icon)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerCell(icon: CategoryIcon, selected: Boolean, onClick: () -> Unit) {
    val colors = TsuzukiTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth().height(PickerCell), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(PickerCell)
                .pressScale(interaction)
                .clip(CircleShape)
                .background(if (selected) colors.accent else Color.Transparent)
                .selectable(selected, interaction, null, role = Role.RadioButton, onClick = onClick)
                .semantics { contentDescription = icon.label },
            contentAlignment = Alignment.Center,
        ) {
            TsuzukiIcon(icon.image, null, Modifier.size(24.dp), tint = if (selected) colors.onAccent else colors.text)
        }
    }
}

private val PickerShadow = Color.Black.copy(alpha = 0.35f)
private const val FadeMillis = 150
