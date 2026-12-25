package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.errnolink.tsuzuki.designsystem.GlassBox
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.LiquidGlassGeometry
import dev.errnolink.tsuzuki.designsystem.liquidSelectionLens
import dev.errnolink.tsuzuki.designsystem.rememberGlassLensSource
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.MorphingSearchButton
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.VelocityCarryTracker
import dev.errnolink.tsuzuki.designsystem.pressScale
import dev.errnolink.tsuzuki.ui.motion.smoothstep
import dev.errnolink.tsuzuki.designsystem.rememberSelectionBarContent
import dev.errnolink.tsuzuki.designsystem.selectionBarContent
import androidx.compose.runtime.Composable
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun TsuzukiTabBarCurrent(
    tabs: List<TsuzukiTab>,
    selectedIndex: Int,
    isInline: Boolean,
    /** How far the fold is; read in layout and draw only. */
    progress: () -> Float,
    onExpand: () -> Unit,
    showLabels: Boolean = true,
    search: TopBarSearch? = null,
    modifier: Modifier = Modifier,
    colors: TsuzukiTabBarColors = TsuzukiTabBarDefaults.colors(),
    shapes: TsuzukiTabBarShapes = TsuzukiTabBarDefaults.shapes(),
    sizes: TsuzukiTabBarSizes = TsuzukiTabBarDefaults.sizes(),
    glass: GlassContext? = LocalShellGlass.current,
    /** NAV-05: the shell's hoisted pill; survives bar remounts. */
    pill: TsuzukiPillMotion,
    /** Names beside the icons, each item as wide as it needs, and the bar as wide as its items. Null for even items with names below. */
    beside: BesideNames? = null,
) {
    val motion = TsuzukiTheme.motion
    // Design 2B: while the field is up the whole bar fades and shrinks away on the very flight
    // that grows the field (Kasane's one-transition rule), and grows back in from its own
    // position on the close flight — the bar no longer folds into the current tab's circle.
    // MOT-05: the bar is gone by 35 % of the flight (smoothstep), not glued to it 1:1.
    // WP6.3: the flight progress is read in draw through the lambda below; composition only
    // derives the interactive flip.
    val searchAway = remember(search) { derivedStateOf { search?.state?.flightProgress?.coerceIn(0f, 1f) ?: 0f } }
    val folded = isInline
    val interactive by remember(searchAway) { derivedStateOf { searchAway.value < 0.5f } }

    Box(modifier = modifier) {
        val awayLayer = Modifier.graphicsLayer {
            val away = searchAway.value
            alpha = searchTabBarAlpha(away, search?.state?.expanded == true)
            val scale = 1f - SearchAwayShrink * away
            scaleX = scale
            scaleY = scale
        }
        if (beside != null) {
            Row(Modifier.height(sizes.barHeight)) {
                TabCapsule(
                    tabs = tabs,
                    selectedIndex = selectedIndex,
                    isInline = folded,
                    showLabels = showLabels,
                    progress = progress,
                    onExpand = onExpand,
                    onSelectTab = { index -> tabs.getOrNull(index)?.onClick() },
                    expandedWidthPx = { 0f },
                    interactive = interactive,
                    colors = colors,
                    shapes = shapes,
                    sizes = sizes,
                    glass = glass,
                    pill = pill,
                    beside = beside,
                    modifier = Modifier.fillMaxHeight().then(awayLayer),
                )
                search?.let {
                    Spacer(Modifier.width(sizes.componentSpacing))
                    MorphingSearchButton(
                        state = it.state,
                        glass = glass,
                        modifier = Modifier.fillMaxHeight().aspectRatio(1f),
                        contentDescription = it.placeholder,
                    )
                }
            }
            return@Box
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(sizes.componentSpacing),
            modifier = Modifier.fillMaxWidth(),
        ) {

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(sizes.barHeight),
            ) {
                val containerWidthPx = constraints.maxWidth.toFloat()
                // The search circle's slot width rides the same .nav spring as the fold, so the
                // capsule's width budget changes continuously — no re-measure jump when a
                // screen's search declaration appears or leaves (one continuous morph).
                val searchSlot = remember { Animatable(if (search != null) 1f else 0f) }
                LaunchedEffect(search != null) {
                    searchSlot.animateTo(if (search != null) 1f else 0f, KasaneSprings.nav(motion.reduced))
                }
                // WP6.3: the slot's animated width is read in the capsule's own layout, never in
                // composition — the slot animation does not recompose the bar.
                val searchBlockUnitPx = with(LocalDensity.current) {
                    sizes.barHeight.toPx() + 2 * sizes.componentSpacing.toPx()
                }
                val expandedWidthPx = { (containerWidthPx - searchBlockUnitPx * searchSlot.value).coerceAtLeast(0f) }
                val slotVisible by remember { derivedStateOf { searchSlot.value > 0.001f } }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(sizes.componentSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    TabCapsule(
                        tabs = tabs,
                        selectedIndex = selectedIndex,
                        isInline = folded,
                        showLabels = showLabels,
                        progress = progress,
                        onExpand = onExpand,
                        onSelectTab = { index ->
                            if (index in tabs.indices) {
                                tabs[index].onClick()
                            }
                        },
                        expandedWidthPx = expandedWidthPx,
                        interactive = interactive,
                        colors = colors,
                        shapes = shapes,
                        sizes = sizes,
                        glass = glass,
                        pill = pill,
                        modifier = Modifier.fillMaxHeight().then(awayLayer),
                    )

                    Spacer(Modifier.weight(1f))

                    // The trailing circle is the search trigger (iOS 26 tab bar): it pours into the
                    // bottom field, which the shell's dock hosts; it hides under the flying drop.
                    // Its arrival rides the same nav spring as the slot width (no second tween).
                    if (search != null || slotVisible) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .graphicsLayer {
                                    alpha = searchSlot.value
                                    val scale = 0.6f + 0.4f * searchSlot.value
                                    scaleX = scale
                                    scaleY = scale
                                },
                        ) {
                            search?.let { activeSearch ->
                                MorphingSearchButton(
                                    state = activeSearch.state,
                                    glass = glass,
                                    modifier = Modifier.fillMaxHeight().aspectRatio(1f),
                                    contentDescription = activeSearch.placeholder,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabCapsule(
    tabs: List<TsuzukiTab>,
    selectedIndex: Int,
    isInline: Boolean,
    showLabels: Boolean,
    progress: () -> Float,
    onExpand: () -> Unit,
    onSelectTab: (Int) -> Unit,
    /** WP6.3: read in layout/draw below — the search-slot animation never recomposes the capsule. */
    expandedWidthPx: () -> Float,
    interactive: Boolean = true,
    colors: TsuzukiTabBarColors,
    shapes: TsuzukiTabBarShapes,
    sizes: TsuzukiTabBarSizes,
    glass: GlassContext?,
    /** NAV-05: hoisted to the shell — the pill survives bar remounts instead of re-seeding. */
    pill: TsuzukiPillMotion,
    beside: BesideNames? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val haptics = TsuzukiTheme.haptics
    val currentTab = tabs.getOrNull(selectedIndex)
    val capsuleShape = shapes.tabBarShape as? CornerBasedShape ?: RoundedCornerShape(100)
    val collapsedTapLabel = stringResource(MR.strings.tsuzuki_expand_navigation)
    val labelStyle = TsuzukiTheme.typography.caption2.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = sizes.labelFontSize,
        lineHeight = sizes.labelLineHeight,
    )
    val barHeightPx = with(density) { sizes.barHeight.toPx() }
    val iconSizePx = with(density) { sizes.iconSize.toPx() }
    // The same gap the label Spacer uses below: the fold's icon lift is computed from this stack,
    // and a 6 dp model over a 3 dp layout left the folded circle's icon 1.5 dp low.
    val labelGap = 3.dp
    val labelGapPx = with(density) { labelGap.toPx() }
    val labelLineHeightPx = with(density) { sizes.labelLineHeight.toPx() }
    val padLeftPx = with(density) { sizes.tabExpandedContentPadding.calculateLeftPadding(layoutDirection).toPx() }
    val padRightPx = with(density) { sizes.tabExpandedContentPadding.calculateRightPadding(layoutDirection).toPx() }
    val padTopPx = with(density) { sizes.tabExpandedContentPadding.calculateTopPadding().toPx() }
    val padBottomPx = with(density) { sizes.tabExpandedContentPadding.calculateBottomPadding().toPx() }

    val tabCount = tabs.size

    val selectedTabIndex = selectedIndex.coerceIn(0, (tabCount - 1).coerceAtLeast(0))
    val named = beside?.let { rememberBesideWidths(tabs, selectedTabIndex, it) }

    // WP6.3: every value derived from the animated capsule width is a function read at its point
    // of use (layout, draw or an input event), so the slot animation runs without recomposition.
    fun expandedWidth(): Float = named?.let { it.total() + padLeftPx + padRightPx } ?: expandedWidthPx()
    // A bar with names beside its icons folds to the whole chosen item; the other one to the icon's circle.
    fun collapsedWidth(): Float = named?.let { it.width(selectedTabIndex) + padLeftPx + padRightPx }
        ?: barHeightPx.coerceAtMost(expandedWidth().coerceAtLeast(barHeightPx))
    fun contentBoxWidth(): Float = expandedWidth().coerceAtLeast(0f)
    fun innerWidth(): Float = (contentBoxWidth() - padLeftPx - padRightPx).coerceAtLeast(0f)
    /** One tab's share of the way along the bar. */
    fun tabStep(): Float = if (tabCount > 0) innerWidth() / tabCount else 0f
    /** The place of item [index] in the bar, from the left whichever way it is read. */
    fun itemLeft(index: Int): Float {
        val start = named?.start(index) ?: (index * tabStep())
        return padLeftPx + if (isRtl) innerWidth() - start - (named?.width(index) ?: tabStep()) else start
    }
    fun itemWidth(index: Int): Float = named?.width(index) ?: tabStep()
    /** Between two items the mark is between their widths and between their places. */
    fun markWidth(position: Float): Float = if (named == null || tabCount == 0) tabStep() else {
        val at = position.coerceIn(0f, tabCount - 1f)
        lerp(named.width(at.toInt()), named.width((at.toInt() + 1).coerceAtMost(tabCount - 1)), at - at.toInt())
    }
    fun markCenter(position: Float): Float = if (named == null || tabCount == 0) {
        padLeftPx + calculatePillCenter(position, tabStep(), tabStep(), isRtl, innerWidth())
    } else {
        val at = position.coerceIn(0f, tabCount - 1f)
        val first = at.toInt()
        val next = (first + 1).coerceAtMost(tabCount - 1)
        // Past either end the finger still pulls it a little.
        lerp(itemLeft(first) + itemWidth(first) / 2f, itemLeft(next) + itemWidth(next) / 2f, at - first) +
            (position - at) * tabStep() * (if (isRtl) -1f else 1f)
    }
    fun shiftX(travel: Float): Float = slotShiftX(travel, markCenter(pill.position), collapsedWidth() / 2f)

    // Folded to a whole item, the bar still says that it is the chosen one.
    fun markAlpha(): Float = if (beside != null) 1f else morphIndicatorAlpha(progress())

    val contentInnerHeightPx = (barHeightPx - padTopPx - padBottomPx).coerceAtLeast(0f)
    val stackHeightPx = iconSizePx + if (showLabels && beside == null) labelGapPx + labelLineHeightPx else 0f
    val expandedIconCenterY = padTopPx + (contentInnerHeightPx - stackHeightPx).coerceAtLeast(0f) / 2f + iconSizePx / 2f
    val iconLiftYPx = barHeightPx / 2f - expandedIconCenterY

    val reduceAnimation = TsuzukiTheme.motion.reduced
    pill.reduceMotion = reduceAnimation

    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelectTab)
    var dragTotalPx by remember { mutableFloatStateOf(0f) }
    // First attach of the (hoisted) pill snaps to the current tab: a bar that remounts must not
    // fly the pill in from the seed index (NAV-05).
    var pillSeeded by remember { mutableStateOf(false) }
    LaunchedEffect(selectedIndex) {
        if (!pillSeeded) {
            pill.snapTo(selectedIndex)
            pillSeeded = true
        } else if (pill.dragging) {
            pill.release(selectedIndex)
            dragTotalPx = 0f
        }
        pill.animateTo(selectedIndex)
    }

    LaunchedEffect(tabCount) {
        pill.snapTo(selectedIndex)
    }

    val indicatorInsetPx = with(density) { 4.dp.toPx() }
    val pillHeightPx = (barHeightPx - 2f * indicatorInsetPx).coerceAtLeast(0f)
    val liftGrowthPx = with(density) { PillLiftGrowth.toPx() }
    val liftedHeightPx = pillHeightPx + liftGrowthPx
    val liftScale = if (pillHeightPx > 0f) liftedHeightPx / pillHeightPx else 1f
    // A wide mark grows by as much as it does upwards, not by the same share of its width.
    fun liftedWidth(rest: Float): Float = if (beside == null) rest * liftScale else rest + liftGrowthPx
    val lensScale = if (pillHeightPx > 0f) (pillHeightPx + with(density) { LensLiftGrowth.toPx() }) / pillHeightPx else 1f

    fun pillCenterInCapsule(position: Float): Offset = Offset(shiftX(progress()) + markCenter(position), barHeightPx / 2f)

    val dragEdgeResistance = 0.25f
    val tracker = remember { VelocityCarryTracker() }

    val dragModifier = if (!isInline && interactive) {
        Modifier.pointerInput(tabCount, isRtl) {
            detectHorizontalDragGestures(
                onDragStart = {
                    tracker.onStart(0f)
                    pill.startDrag()
                    dragTotalPx = 0f
                },
                onDragEnd = {
                    val releaseVelocityPx = tracker.resolveReleaseVelocity(0f, dragTotalPx)
                    tracker.reset()
                    if (pill.dragging) {
                        val step = tabStep()
                        val target = tabDragTarget(currentSelected, dragTotalPx, step, releaseVelocityPx, tabCount)
                        pill.release(target, if (step > 0f) releaseVelocityPx / step else 0f)
                        if (target != currentSelected) {
                            haptics.select()
                            currentOnSelect(target)
                        }
                    }
                    dragTotalPx = 0f
                },
                onDragCancel = {
                    tracker.reset()
                    if (pill.dragging) {
                        pill.release(currentSelected)
                    }
                    dragTotalPx = 0f
                },
            ) { change, dragAmount ->
                change.consume()
                if (!pill.dragging) return@detectHorizontalDragGestures
                val stepDelta = if (isRtl) -dragAmount else dragAmount
                dragTotalPx += stepDelta
                tracker.onMove(dragTotalPx)
                val lastTab = (tabCount - 1).coerceAtLeast(0)
                val step = tabStep()
                val rawPosition = if (step > 0f) {
                    currentSelected + dragTotalPx / step
                } else {
                    currentSelected.toFloat()
                }
                val resisted = when {
                    rawPosition < 0f -> rawPosition * dragEdgeResistance
                    rawPosition > lastTab -> lastTab + (rawPosition - lastTab) * dragEdgeResistance
                    else -> rawPosition
                }
                pill.dragTo(resisted)
            }
        }
    } else {
        Modifier
    }

    val capsuleInteraction = remember { MutableInteractionSource() }

    val lensSource = rememberGlassLensSource(glass)
    val barContent = rememberSelectionBarContent()
    // The capsule and the held lens share one box: the lens grows past the capsule's edge, so it
    // lives outside the capsule's clip.
    val lensCapsule = remember { LensCapsule() }
    Box(
        modifier.layout { measurable, constraints ->
            // WP6.3: the slot-driven width is read here (and pill.stepDp refreshed), so the slot
            // animation drives layout without recomposing the capsule.
            pill.stepDp = if (density.density > 0f) tabStep() / density.density else 0f
            val width = tabMorphCapsuleWidthPx(progress(), expandedWidth(), collapsedWidth()).roundToInt().coerceAtLeast(0)
            lensCapsule.width = width
            lensCapsule.height = constraints.maxHeight
            val placeable = measurable.measure(Constraints.fixed(width, constraints.maxHeight))
            layout(width, constraints.maxHeight) {
                placeable.place(0, 0)
            }
        },
    ) {
    GlassSurface(
        context = glass,
        shape = capsuleShape,
        material = GlassMaterial.Thick,
        modifier = Modifier
            .matchParentSize()
            // The bar's own content (glass, pill, rows) is what the held lens magnifies.
            .then(if (lensSource.live) Modifier.selectionBarContent(barContent) else Modifier)
            .then(
                if (isInline && currentTab != null) {
                    Modifier
                        .pressScale(capsuleInteraction)
                        .clickable(
                            enabled = interactive,
                            onClick = {
                                haptics.select()
                                onExpand()
                            },
                            indication = null,
                            interactionSource = capsuleInteraction,
                        )
                        .tabHold(currentTab.hold.takeIf { interactive })
                        .semantics {
                            contentDescription = "${currentTab.title}, $collapsedTapLabel"
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(capsuleShape),
        ) {
            val showPill = selectedIndex in tabs.indices && tabCount > 0 && pillHeightPx > 0f
            if (showPill) {
                val lensLift = ((pill.liftX + pill.liftY) / 2f).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = markAlpha() }
                        .then(
                            pill.placement(
                                { Size(markWidth(pill.position), pillHeightPx) },
                                { Size(liftedWidth(markWidth(pill.position)), liftedHeightPx) },
                                { pillCenterInCapsule(pill.position) },
                            ) {
                                pillTravelStretch(pill.travelProgress(), pill.travelSpanSteps() * pill.stepDp)
                            },
                        ),
                ) {
                    // Expressive tint at rest; it yields to the brighter glass as the pill lifts.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 1f - (if (lensSource.live) 1f else 0.45f) * lensLift }
                            .background(colors.indicatorColor, RoundedCornerShape(100)),
                    )
                    // The held lens without a live backdrop: brighter than the tint, with a
                    // specular rim (lens.css lifted). With one, the real lens draws above the bar.
                    if (!lensSource.live) Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = lensLift }
                            .drawBehind {
                                val radius = CornerRadius(size.height / 2f)
                                drawRoundRect(color = Color.White.copy(alpha = 0.07f), cornerRadius = radius)
                                val ring = Stroke(1.dp.toPx())
                                drawRoundRect(
                                    color = Color.White.copy(alpha = 0.55f),
                                    topLeft = Offset(ring.width / 2f, ring.width / 2f),
                                    size = Size(
                                        (size.width - ring.width).coerceAtLeast(0f),
                                        (size.height - ring.width).coerceAtLeast(0f),
                                    ),
                                    cornerRadius = radius,
                                    style = ring,
                                )
                            },
                    )
                }
            }
             Box(
                 modifier = Modifier
                     .layout { measurable, constraints ->
                         val travel = progress().coerceIn(0f, 1f)
                         val placeable = measurable.measure(
                             Constraints.fixed(contentBoxWidth().roundToInt().coerceAtLeast(0), constraints.maxHeight),
                         )
                         layout(constraints.maxWidth, constraints.maxHeight) {
                            // The lens shift follows the PILL's spring position, not the static
                            // selection: a tab switch while collapsed glides the old tab's icon
                            // out of the circle and the new one in — no teleport, no identity
                            // swap (one continuous morph, one progress).
                             placeable.place(
                                shiftX(travel).roundToInt(),
                                 lerp(0f, iconLiftYPx, travel).roundToInt(),
                             )
                         }
                     }
                    .semantics { if (isInline) invisibleToUser() }
                    .then(dragModifier)
                    .padding(
                        start = with(density) { padLeftPx.toDp() },
                        end = with(density) { padRightPx.toDp() },
                        top = with(density) { padTopPx.toDp() },
                        bottom = with(density) { padBottomPx.toDp() },
                    ),
            ) {
                BarItems({ itemLeft(it) - padLeftPx }, ::itemWidth, Modifier.fillMaxSize()) {
                    tabs.forEachIndexed { tabIndex, tab ->
                        val tabSelected = tabIndex == selectedIndex
                        // Kasane: the tab the lens is over previews as selected (colour and fill).
                        val underLens = pill.dragging && abs(pill.position - tabIndex) < 0.5f
                        val visualSelected = tabSelected || underLens
                        val tabInteraction = remember { MutableInteractionSource() }
                        val name: @Composable () -> Unit = {
                            TsuzukiText(
                                text = tab.title,
                                modifier = Modifier
                                    .graphicsLayer {
                                        alpha = when {
                                            named != null -> named.open(tabIndex)
                                            visualSelected -> morphLabelAlpha(progress())
                                            // N17: the label dims while the travelling pill crosses it.
                                            else -> tabLabelAlphaUnderPill(pill.position, tabIndex, selectedIndex)
                                        }
                                    }
                                    .semantics { if (!tabSelected) invisibleToUser() },
                                style = beside?.style ?: labelStyle,
                                color = if (visualSelected) colors.textColor else colors.unselectedTextColor,
                                maxLines = 1,
                                overflow = if (beside == null) TextOverflow.Ellipsis else TextOverflow.Clip,
                            )
                        }
                        TabItem(
                            beside = beside != null,
                            icon = { CompositionLocalProvider(LocalShellTabSelected provides visualSelected) { tab.icon() } },
                            name = name.takeIf { showLabels },
                            nameGap = if (beside == null) labelGap else BesideNames.gap(tab),
                            // A menu under the held tab: at the top of the page there is no room for the names to rise into.
                            menu = tab.menu.takeIf { beside != null },
                            modifier = Modifier
                                .graphicsLayer {
                                    if (!visualSelected) {
                                        val fade = slotAlpha(
                                            left = itemLeft(tabIndex),
                                            width = itemWidth(tabIndex),
                                            progress = progress(),
                                            expandedWidthPx = expandedWidth(),
                                            collapsedWidthPx = collapsedWidth(),
                                            selectedCenter = itemLeft(selectedTabIndex) + itemWidth(selectedTabIndex) / 2f,
                                        )
                                        alpha = fade
                                        val s = 1f - MorphOthersShrink * (1f - fade)
                                        scaleX = s
                                        scaleY = s
                                    }
                                }
                                .then(
                                    if (isInline || !interactive) {
                                        Modifier
                                    } else if (beside != null) {
                                        Modifier.barItem(tabInteraction, Role.Tab, tab.title, tab.menu) {
                                            haptics.select()
                                            onSelectTab(tabIndex)
                                        }
                                    } else {
                                        Modifier.clickable(
                                            interactionSource = tabInteraction,
                                            indication = null,
                                            role = Role.Tab,
                                            onClickLabel = tab.title,
                                        ) {
                                            haptics.select()
                                            onSelectTab(tabIndex)
                                        }.tabHold(tab.hold)
                                    },
                                )
                                .semantics {
                                    selected = tabSelected
                                    if (!showLabels || !tabSelected) contentDescription = tab.title
                                },
                        )
                    }
                }
            }

            // The selected-colour copy of the rows, clipped to the lens rect: recorded with the
            // bar so the held lens magnifies a label that is half-tinted mid-drag.
            if (showPill && lensSource.live) {
                Box(
                    Modifier
                        .layout { measurable, constraints ->
                            // The copy is not magnified: it sits exactly on the bar's own icons, so where the
                            // lens edge crosses an icon the two halves meet without a seam. The clip grows
                            // with the lens instead of scaling the content.
                            val stretch = pillTravelStretch(pill.travelProgress(), pill.travelSpanSteps() * pill.stepDp)
                            val sx = (1f + (lensScale - 1f) * pill.liftX) * (1f + stretch)
                            val sy = 1f + (lensScale - 1f) * pill.liftY
                            val w = (markWidth(pill.position) * sx).roundToInt().coerceAtLeast(1)
                            val h = (pillHeightPx * sy).roundToInt().coerceAtLeast(1)
                            val placeable = measurable.measure(Constraints.fixed(w, h))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeable.placeWithLayer(0, 0) {
                                    val center = pillCenterInCapsule(pill.position)
                                    translationX = center.x - w / 2f
                                    translationY = center.y - h / 2f
                                    val lift = ((pill.liftX + pill.liftY) / 2f).coerceIn(0f, 1f)
                                    val fade = (lift / 0.2f).coerceIn(0f, 1f)
                                    alpha = fade * fade * (3f - 2f * fade) * markAlpha()
                                    shape = RoundedCornerShape(50)
                                    clip = true
                                }
                            }
                        }
                        .semantics { invisibleToUser() },
                ) {
                    BarItems(
                        { itemLeft(it) - padLeftPx },
                        ::itemWidth,
                        Modifier
                            .layout { measurable, constraints ->
                                val w = constraints.maxWidth
                                val h = constraints.maxHeight
                                val full = measurable.measure(Constraints.fixed(lensCapsule.width, lensCapsule.height))
                                layout(w, h) {
                                    val center = pillCenterInCapsule(pill.position)
                                    full.place((w / 2f - center.x).roundToInt(), (h / 2f - center.y).roundToInt())
                                }
                            }
                            .padding(
                                start = with(density) { padLeftPx.toDp() },
                                end = with(density) { padRightPx.toDp() },
                                top = with(density) { padTopPx.toDp() },
                                bottom = with(density) { padBottomPx.toDp() },
                            ),
                    ) {
                        tabs.forEachIndexed { tabIndex, tab ->
                            val underLens = abs(pill.position - tabIndex) < 0.5f
                            TabItem(
                                beside = beside != null,
                                icon = { CompositionLocalProvider(LocalShellTabSelected provides underLens) { tab.icon() } },
                                name = if (!showLabels) null else {
                                    {
                                        TsuzukiText(
                                            text = tab.title,
                                            modifier = if (named == null) Modifier else Modifier.graphicsLayer { alpha = named.open(tabIndex) },
                                            style = beside?.style ?: labelStyle,
                                            color = if (underLens) colors.textColor else colors.unselectedTextColor,
                                            maxLines = 1,
                                            overflow = if (beside == null) TextOverflow.Ellipsis else TextOverflow.Clip,
                                        )
                                    }
                                },
                                nameGap = if (beside == null) labelGap else BesideNames.gap(tab),
                                menu = null,
                                modifier = Modifier,
                            )
                        }
                    }
                }
            }

            val badgeHidden = beside == null && tabs.withIndex().any { (index, tab) -> tab.badge && index != selectedIndex }
            if (badgeHidden) {
                Box(
                    modifier = Modifier
                        .offset(y = with(density) { (barHeightPx * 0.2f).toDp() })
                        .size(sizes.badgeSize * 0.6f)
                        .graphicsLayer {
                            alpha = morphBadgeDotAlpha(progress())
                            // Follows the collapsed capsule's edge; read here, not in composition.
                            translationX = collapsedWidth() * 0.64f
                        }
                        .background(colors.badgeColor, CircleShape)
                        .semantics { invisibleToUser() },
                )
            }
        }
    }
    if (lensSource.live && selectedIndex in tabs.indices && tabCount > 0 && pillHeightPx > 0f) {
        Box(
            Modifier
                .layout { measurable, constraints ->
                    val w = markWidth(pill.position).roundToInt().coerceAtLeast(1)
                    val h = pillHeightPx.roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.placeWithLayer(0, 0) {
                            val center = pillCenterInCapsule(pill.position)
                            translationX = center.x - w / 2f
                            translationY = center.y - h / 2f
                        }
                    }
                }
                .liquidSelectionLens(
                    glass,
                    barContent,
                    geometry = { w, h ->
                        // The lens fills this node: the layer scale below carries the lift wobble
                        // and travel stretch, the pass magnifies the page+bar backdrop by 1.15x.
                        LiquidGlassGeometry(
                            GlassBox.Empty,
                            GlassBox(w / 2f, h / 2f, w / 2f, h / 2f, minOf(w, h) / 2f),
                            0f,
                            1f + 0.15f * ((pill.liftX + pill.liftY) / 2f),
                            Offset(w / 2f, h / 2f),
                        )
                    },
                    lift = { (pill.liftX + pill.liftY) / 2f },
                ) {
                    // Width and height ride their own lift springs (different damping), so the
                    // lens wobbles like a held drop; travel stretches it along the move.
                    val stretch = pillTravelStretch(pill.travelProgress(), pill.travelSpanSteps() * pill.stepDp)
                    scaleX = (1f + (lensScale - 1f) * pill.liftX) * (1f + stretch)
                    scaleY = 1f + (lensScale - 1f) * pill.liftY
                    alpha *= markAlpha()
                },
        )
    }
    }
}

/** The items of the bar at the places it gives them, read while they are laid out. */
@Composable
private fun BarItems(left: (Int) -> Float, width: (Int) -> Float, modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        // Both sides of an item are rounded from one number, so neighbours neither gap nor overlap.
        val placed = measurables.mapIndexed { index, item ->
            val from = left(index).roundToInt()
            from to item.measure(Constraints.fixed(((left(index) + width(index)).roundToInt() - from).coerceAtLeast(0), constraints.maxHeight))
        }
        layout(constraints.maxWidth, constraints.maxHeight) { placed.forEach { (at, item) -> item.place(at, 0) } }
    }
}

/** An icon with its name below it, in the middle, or [beside] it from the start. */
@Composable
private fun TabItem(
    beside: Boolean,
    icon: @Composable () -> Unit,
    name: (@Composable () -> Unit)?,
    nameGap: Dp,
    menu: TabMenu?,
    modifier: Modifier,
) {
    if (!beside) {
        Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            icon()
            if (name != null) {
                Spacer(Modifier.height(nameGap))
                name()
            }
        }
        return
    }
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        // The name keeps its line while the item closes over it.
        Row(
            Modifier.fillMaxSize().clip(CircleShape).wrapContentWidth(Alignment.Start, unbounded = true).padding(start = BesideNames.Start),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            if (name != null) {
                Spacer(Modifier.width(nameGap))
                name()
            }
        }
        if (menu != null) Box(Modifier.align(Alignment.BottomStart)) { menu.Content() }
    }
}

private class LensCapsule {
    var width = 0
    var height = 0
}
