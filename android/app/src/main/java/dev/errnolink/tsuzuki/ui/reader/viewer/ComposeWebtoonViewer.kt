// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): org/nekomanga/presentation/screens/reader/viewer/ComposeWebtoonViewer.kt (Neko #3486)
package dev.errnolink.tsuzuki.ui.reader.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.stage.LocalReaderStage
import dev.errnolink.tsuzuki.ui.reader.stage.StripOverscan
import dev.errnolink.tsuzuki.ui.reader.stage.stripRoom
import dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget
import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransition
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransitionUiModel
import dev.errnolink.tsuzuki.reader.engine.model.ReaderNavCommand
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import dev.errnolink.tsuzuki.reader.engine.model.areTransitionsEquivalent as modelAreTransitionsEquivalent
import dev.errnolink.tsuzuki.reader.engine.model.continuesInto
import dev.errnolink.tsuzuki.reader.engine.model.isEquivalentTo
import dev.errnolink.tsuzuki.reader.engine.model.isSameChapter as modelIsSameChapter
import dev.errnolink.tsuzuki.reader.engine.viewer.webtoon.WebtoonActiveItemResolver
import dev.errnolink.tsuzuki.ui.reader.overview.StripMeasure
import dev.errnolink.tsuzuki.reader.engine.viewer.webtoon.WebtoonScrollAnchorResolver
import dev.errnolink.tsuzuki.reader.engine.viewer.webtoon.WebtoonScrollGatingPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.roundToInt

internal class ScrollAnchorState(
    var item: ReaderUiItem? = null,
    var offset: Int = 0,
) {
    fun target(
        items: List<ReaderUiItem>,
        previousItems: List<ReaderUiItem>,
        config: WebtoonViewerConfigUiModel,
        lastActiveItem: ReaderUiItem?,
        firstVisibleIndex: Int,
        chapterJump: Boolean,
    ): WebtoonScrollAnchorResolver.AnchorTarget? {
        if (chapterJump) {
            val target = items.getOrNull(config.initialIndex) ?: return null
            if (target.chapterId != config.activeChapterId) return null
            return WebtoonScrollAnchorResolver.AnchorTarget(config.initialIndex, 0, target)
        }
        return WebtoonScrollAnchorResolver.resolveReanchorTarget(
            items = items,
            lastFirstVisibleItem = item,
            lastFirstVisibleOffset = offset,
            lastActiveItem = lastActiveItem,
            activeChapterId = config.activeChapterId,
            currentFirstVisibleIndex = firstVisibleIndex,
            previousItems = previousItems,
        )
    }
}

/**
 * Pure stateless Jetpack Compose viewer for continuous Webtoon vertical reading. Decoupled from
 * legacy View models, DownloadManager, and Service Locators.
 */
@Composable
fun ComposeWebtoonViewer(
    items: List<ReaderUiItem>,
    config: WebtoonViewerConfigUiModel,
    navCommands: Flow<ReaderNavCommand>,
    onActiveItemChanged: (Int) -> Unit,
    onPageSelected: (ReaderPage) -> Unit,
    onTransitionSelected: (ChapterTransition) -> Unit,
    onPageLongTap: (ReaderPage) -> Unit,
    onNavigateAdjacent: (forward: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onWebtoonProgressChanged: ((progress: Float, viewportFraction: Float, pageIndex: Int, inPageFraction: Float) -> Unit)? = null,
    /** Hears how the strip lies on the screen, whenever that changes. */
    onMeasured: (StripMeasure) -> Unit = {},
) {
    val start = rememberStripStart(items, config.initialIndex)
    val lazyListState = start.list
    val zoomState = rememberWebtoonZoomState()
    val onStage = LocalReaderStage.current != null
    val coroutineScope = rememberCoroutineScope()
    val tapClaim = LocalTapNavigationClaim.current ?: remember { TapNavigationClaim() }

    val currentItems by rememberUpdatedState(items)
    val activeChapterId by rememberUpdatedState(config.activeChapterId)
    val currentConfig by rememberUpdatedState(config)
    val currentOnPageSelected by rememberUpdatedState(onPageSelected)
    val currentOnTransitionSelected by rememberUpdatedState(onTransitionSelected)
    val currentOnActiveItemChanged by rememberUpdatedState(onActiveItemChanged)
    val currentOnProgressChanged by rememberUpdatedState(onWebtoonProgressChanged)

    val scrollAnchorState = remember { ScrollAnchorState(items.getOrNull(lazyListState.firstVisibleItemIndex), 0) }
    var lastActiveItem by remember { mutableStateOf<ReaderUiItem?>(null) }
    var lastDispatchedPage by remember { mutableStateOf<ReaderPage?>(null) }
    var lastProcessedItems by remember { mutableStateOf(items) }
    var lastChapter by remember { mutableStateOf(config.activeChapterId) }

    // 1. Consume unidirectional programmatic navigation commands
    LaunchedEffect(navCommands) {
        navCommands.collect { cmd ->
            start.wanted = null
            executeWebtoonNavCommand(
                command = cmd,
                lazyListState = lazyListState,
                items = currentItems,
                config = currentConfig,
                scrollAnchorState = scrollAnchorState,
                zoomScale = zoomState.scale,
                onStage = onStage,
                onUnknownHeight = { start.wanted = it },
            )
        }
    }

    // A place inside a page whose height was not known is found once its picture is there. A finger ends the search.
    LaunchedEffect(start) {
        launch {
            lazyListState.interactionSource.interactions.collect { if (it is DragInteraction.Start) start.wanted = null }
        }
        snapshotFlow {
            if (start.wanted == null) null else lazyListState.layoutInfo to currentItems
        }.collect { now ->
            val (index, offset) = now?.let { (_, there) -> start.settle(there) } ?: return@collect
            currentItems.getOrNull(index)?.let { scrollAnchorState.item = it }
            scrollAnchorState.offset = offset
        }
    }

    // 2. Eagerly preload next chapter when chapter or items update
    LaunchedEffect(config.activeChapterId, items) {
        val nextTransition =
            items.firstOrNull {
                it is ReaderUiItem.Transition && it.transition is ChapterTransition.Next
            } as? ReaderUiItem.Transition
        nextTransition?.transition?.to?.let { nextChapter ->
            config.onRequestPreloadChapter?.invoke(nextChapter)
        }
    }

    // 3. Maintain scroll anchor across item mutations, prepends, splits, and chapter transitions
    val chapterJump = lastChapter != config.activeChapterId && config.openedByHand == config.activeChapterId
    if (items !== lastProcessedItems || chapterJump) {
        val target = scrollAnchorState.target(
            items, lastProcessedItems, config, lastActiveItem, lazyListState.firstVisibleItemIndex, chapterJump,
        )
        if (target != null) {
            if (chapterJump) {
                start.wanted = null
                lastActiveItem = null
            }
            val currentFirstItem = lastProcessedItems.getOrNull(lazyListState.firstVisibleItemIndex)
            val shouldScroll =
                chapterJump || target.index != lazyListState.firstVisibleItemIndex ||
                    (currentFirstItem?.let { it::class != target.item::class } == true &&
                        target.offset != lazyListState.firstVisibleItemScrollOffset)
            if (shouldScroll) {
                val liveOffset =
                    if (!chapterJump && currentFirstItem?.isEquivalentTo(target.item) == true) {
                        lazyListState.firstVisibleItemScrollOffset
                    } else {
                        target.offset
                    }
                lazyListState.requestScrollToItem(target.index, liveOffset)
                scrollAnchorState.item = target.item
                scrollAnchorState.offset = liveOffset
            }
        }
    }

    SideEffect {
        lastProcessedItems = items
        if (!chapterJump || items.getOrNull(config.initialIndex)?.chapterId == config.activeChapterId) {
            lastChapter = config.activeChapterId
        }
    }

    LaunchedEffect(items) {
        val currentFirstItem = items.getOrNull(lazyListState.firstVisibleItemIndex)
        val expectedItem = scrollAnchorState.item
        if (expectedItem != null && currentFirstItem?.isEquivalentTo(expectedItem) != true) {
            val targetIndex = items.indexOfFirst { it.isEquivalentTo(expectedItem) }
            if (targetIndex != -1 && targetIndex != lazyListState.firstVisibleItemIndex) {
                lazyListState.scrollToItem(targetIndex, scrollAnchorState.offset)
            }
        }
    }

    // 4. Track first visible item and offset for scroll anchor preservation + storyboard progress
    LaunchedEffect(lazyListState) {
        snapshotFlow {
            lazyListState.firstVisibleItemIndex to lazyListState.firstVisibleItemScrollOffset
        }
            .collect { (firstIndex, firstOffset) ->
                currentItems.getOrNull(firstIndex)?.let { scrollAnchorState.item = it }
                scrollAnchorState.offset = firstOffset
            }
    }

    val entries = remember(items) { items.toWebtoonListEntries() }
    val currentEntries by rememberUpdatedState(entries)
    val activeChapterRange =
        remember(items, config.activeChapterId) {
            computeActiveChapterRange(items, config.activeChapterId)
        }
    val currentActiveChapterRange by rememberUpdatedState(activeChapterRange)

    LaunchedEffect(lazyListState) {
        snapshotFlow {
            val callback = currentOnProgressChanged ?: return@snapshotFlow null
            val screen = lazyListState.layoutInfo.onScreen(onStage)
            val visibleItems = screen.items
            if (visibleItems.isEmpty()) return@snapshotFlow null
            val range = currentActiveChapterRange ?: return@snapshotFlow null
            val firstChIdx = range.first
            val lastChIdx = range.last
            val spanCount = (lastChIdx - firstChIdx + 1).coerceAtLeast(1)
            val firstChVisible = visibleItems.firstOrNull { it.index in firstChIdx..lastChIdx }
            val lastChVisible = visibleItems.lastOrNull { it.index in firstChIdx..lastChIdx }
            val viewportFraction = if (firstChVisible != null && lastChVisible != null) {
                val visibleSpan = (lastChVisible.index - firstChVisible.index + 1).toFloat() / spanCount
                visibleSpan.coerceIn(0.12f, 0.42f)
            } else {
                0.22f
            }
            val rawProgress = when {
                visibleItems.first().index > lastChIdx -> 1f
                visibleItems.last().index < firstChIdx -> 0f
                lastChVisible != null &&
                    lastChVisible.index == lastChIdx &&
                    lastChVisible.offset + lastChVisible.size <= screen.end -> 1f
                firstChVisible != null -> {
                    val itemFraction = (-firstChVisible.offset.toFloat() / firstChVisible.size.coerceAtLeast(1)).coerceIn(0f, 1f)
                    if (spanCount <= 1) {
                        itemFraction
                    } else {
                        ((firstChVisible.index - firstChIdx + itemFraction) / spanCount.toFloat()).coerceIn(0f, 1f)
                    }
                }
                else -> 0f
            }
            val subPage = firstChVisible?.let { visible ->
                resolveWebtoonSubPageState(
                    items = currentItems,
                    itemIndex = visible.index,
                    itemOffsetPx = visible.offset,
                    itemSizePx = visible.size,
                )
            }
            val pageIdx = subPage?.pageIndex ?: -1
            val inPageMilli = ((subPage?.inPageFraction ?: 0f) * 1000f).roundToInt()
            WebtoonProgressSnapshot(
                progressMilli = (rawProgress * 1000f).toInt(),
                viewportCenti = (viewportFraction * 100f).toInt(),
                pageIndex = pageIdx,
                inPageMilli = inPageMilli,
            )
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { snap ->
                currentOnProgressChanged?.invoke(
                    snap.progressMilli / 1000f,
                    snap.viewportCenti / 100f,
                    snap.pageIndex,
                    snap.inPageMilli / 1000f,
                )
            }
    }

    // 5. Resolve active item & dispatch page selections with stationary scroll guard
    LaunchedEffect(lazyListState, config.activeChapterId) {
        snapshotFlow {
            if (currentItems !== lastProcessedItems) return@snapshotFlow null
            val layoutInfo = lazyListState.layoutInfo
            val screen = layoutInfo.onScreen(onStage)
            val visibleItems = screen.items
            if (visibleItems.isEmpty()) return@snapshotFlow null
            val entriesSnapshot = currentEntries
            if (layoutInfo.totalItemsCount != entriesSnapshot.size) return@snapshotFlow null
            val isOutOfSync = visibleItems.any { info ->
                info.index !in entriesSnapshot.indices ||
                    entriesSnapshot[info.index].key != info.key
            }
            if (isOutOfSync) return@snapshotFlow null

            val activeIndex =
                WebtoonActiveItemResolver.resolveActiveIndex(
                    visibleItems = visibleItems,
                    currentItems = currentItems,
                    activeChapterId = activeChapterId,
                    viewportStartOffset = screen.start,
                    viewportEndOffset = screen.end,
                    firstVisibleIndex = lazyListState.firstVisibleItemIndex,
                    firstVisibleScrollOffset = lazyListState.firstVisibleItemScrollOffset,
                )
            activeIndex to currentItems.getOrNull(activeIndex)
        }
            .filterNotNull()
            .distinctUntilChanged { old, new -> old.first == new.first && old.second == new.second }
            .collect { (activeIndex, item) ->
                if (item != null) {
                    val activeItemChanged = lastActiveItem != item
                    lastActiveItem = item
                    if (activeItemChanged) {
                        currentOnActiveItemChanged(activeIndex)

                        val currentPage =
                            when (item) {
                                is ReaderUiItem.Page -> item.page
                                is ReaderUiItem.SplitPage -> item.page
                                is ReaderUiItem.Transition -> null
                            }

                        if (currentPage != null) {
                            val shouldDispatch =
                                WebtoonScrollGatingPolicy.shouldDispatchPageSelection(
                                    activeChapterId = activeChapterId,
                                    candidateChapterId = currentPage.chapter.chapter.id,
                                    isScrollInProgress = lazyListState.isScrollInProgress,
                                )
                            if (shouldDispatch && currentPage != lastDispatchedPage) {
                                lastDispatchedPage = currentPage
                                currentOnPageSelected(currentPage)
                            }
                            // Trigger adjacent chapter preloading near end of chapter
                            val pages = currentPage.chapter.pages
                            if (
                                pages != null && currentPage.chapter.chapter.id == activeChapterId
                            ) {
                                val threshold = maxOf(5, currentConfig.preloadPageAmount)
                                if (pages.size - currentPage.number < threshold) {
                                    val nextTransition =
                                        currentItems.firstOrNull {
                                            it is ReaderUiItem.Transition &&
                                                it.transition is ChapterTransition.Next
                                        } as? ReaderUiItem.Transition
                                    nextTransition?.transition?.to?.let { nextChapter ->
                                        currentConfig.onRequestPreloadChapter?.invoke(nextChapter)
                                    }
                                }
                            }
                        } else if (item is ReaderUiItem.Transition) {
                            currentOnTransitionSelected(item.transition)
                            val toChapter = item.transition.to
                            if (toChapter != null) {
                                currentConfig.onRequestPreloadChapter?.invoke(toChapter)
                            }
                        }
                    }
                }
            }
    }

    LaunchedEffect(config.enableZoomOut, config.pinchToZoomEnabled, config.doubleTapZoomEnabled) {
        if (!config.enableZoomOut && zoomState.scale < 1f) {
            zoomState.reset()
        } else if (!config.pinchToZoomEnabled && !config.doubleTapZoomEnabled && zoomState.scale > 1f) {
            zoomState.reset()
        }
    }

    // 5. Declarative Render Tree
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier =
            modifier.fillMaxSize().then(
                // On a stage the strip gets smaller, and what lies above and below the screen fills the room.
                if (onStage) {
                    Modifier.drawBehind {
                        val beyond = size.height * StripOverscan
                        drawRect(config.backgroundColor, Offset(0f, -beyond), Size(size.width, size.height + beyond * 2f))
                    }
                } else {
                    Modifier.background(config.backgroundColor).clipToBounds()
                },
            ),
    ) {
        val overscan = if (onStage) maxHeight * StripOverscan else 0.dp
        val layoutDirection = LocalLayoutDirection.current
        val aspectPadding =
            calculateWebtoonAspectHorizontalPadding(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                desiredRatio = config.webtoonScaleRatio,
            )
        val effectiveContentPadding =
            calculateEffectiveContentPadding(
                sidePadding = config.sidePadding,
                sidePaddingPercent = config.sidePaddingPercent,
                maxWidth = maxWidth,
                contentPadding = config.contentPadding,
                layoutDirection = layoutDirection,
                aspectRatioPadding = aspectPadding,
                overscan = overscan,
            )
        val pageGapModifier = remember { Modifier.padding(bottom = 16.dp) }
        val measure = with(LocalDensity.current) {
            val sides = effectiveContentPadding.calculateStartPadding(layoutDirection).roundToPx() +
                effectiveContentPadding.calculateEndPadding(layoutDirection).roundToPx()
            StripMeasure(
                width = constraints.maxWidth.toFloat(),
                height = constraints.maxHeight.toFloat(),
                left = effectiveContentPadding.calculateLeftPadding(layoutDirection).roundToPx().toFloat(),
                inner = (constraints.maxWidth - sides).toFloat(),
                gap = if (config.hasGaps) 16.dp.roundToPx().toFloat() else 0f,
                canvas = config.backgroundColor,
            )
        }
        LaunchedEffect(measure) { onMeasured(measure) }
        if (start.wanted != null) {
            val sides =
                effectiveContentPadding.calculateStartPadding(layoutDirection) +
                    effectiveContentPadding.calculateEndPadding(layoutDirection)
            val density = LocalDensity.current
            val gap = if (config.hasGaps) with(density) { 16.dp.roundToPx() } else 0
            start.measured(constraints.maxWidth - with(density) { sides.roundToPx() }) { index ->
                if (entries.getOrNull(index)?.hasGapBelow == true) gap else 0
            }
            start.settle(items)?.let { (_, offset) -> scrollAnchorState.offset = offset }
        }

        LazyColumn(
            state = lazyListState,
            contentPadding = effectiveContentPadding,
            modifier =
                Modifier.fillMaxSize()
                    .layout { measurable, constraints ->
                        val scale = zoomState.scale
                        val targetHeight =
                            if (scale in 0.01f..0.999f) {
                                (constraints.maxHeight / scale).toInt()
                            } else {
                                constraints.maxHeight
                            }
                        val placeable =
                            measurable.measure(
                                constraints.copy(minHeight = targetHeight, maxHeight = targetHeight)
                            )
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }
                    .webtoonOverscrollNavigation(
                        lazyListState = lazyListState,
                        items = currentItems,
                        onNavigateToChapter = currentConfig.onNavigateToChapter,
                        onNavigateAdjacent = onNavigateAdjacent,
                    )
                    .webtoonZoomable(
                        state = zoomState,
                        enableZoomOut = config.enableZoomOut,
                        enablePinchToZoom = config.pinchToZoomEnabled,
                        reduced = TsuzukiTheme.motion.reduced,
                        coroutineScope = coroutineScope,
                    )
                    .webtoonTapNavigation(
                        navigator = currentConfig.navigator,
                        zoomState = zoomState,
                        enableDoubleTapZoom = currentConfig.doubleTapZoomEnabled && currentConfig.doubleTapAnimDuration > 0,
                        doubleTapAnimDuration = currentConfig.doubleTapAnimDuration,
                        menuVisible = currentConfig.menuVisible,
                        coroutineScope = coroutineScope,
                        tapClaim = tapClaim,
                        onToggleMenu = currentConfig.onToggleMenu,
                        onNavigateAdjacent = onNavigateAdjacent,
                        onTapTurn = currentConfig.onTapTurn,
                    )
                    .stripRoom(overscan),
        ) {
            items(
                items = entries,
                key = { it.key },
            ) { entry ->
                val item = entry.item
                val gapModifier =
                    if (config.hasGaps && entry.hasGapBelow) pageGapModifier else Modifier
                when (item) {
                    is ReaderUiItem.Page -> {
                        WebtoonPageItem(
                            page = item.page,
                            backgroundColor = config.backgroundColor,
                            cropBorders = config.cropBorders,
                            colorFilter = config.colorFilter,
                            eInkMode = config.eInkMode,
                            automaticBackground = config.automaticBackground,
                            dualPageSplit = config.dualPageSplit,
                            dualPageInvert = config.dualPageInvert,
                            dualPageRotate = config.dualPageRotate,
                            dualPageRotateReverse = config.dualPageRotateReverse,
                            onLongClick = { onPageLongTap(item.page) },
                            tapClaim = tapClaim,
                            modifier = gapModifier,
                        )
                    }
                    is ReaderUiItem.SplitPage -> {
                        WebtoonPageItem(
                            split = item.split,
                            backgroundColor = config.backgroundColor,
                            cropBorders = config.cropBorders,
                            colorFilter = config.colorFilter,
                            eInkMode = config.eInkMode,
                            automaticBackground = config.automaticBackground,
                            onLongClick = { onPageLongTap(item.page) },
                            tapClaim = tapClaim,
                            modifier = gapModifier,
                        )
                    }
                    is ReaderUiItem.Transition -> {
                        val uiModel =
                            item.transitionUiModel ?: ChapterTransitionUiModel.from(item.transition)
                        ReaderTransitionPage(
                            uiModel = uiModel,
                            onRetry = {
                                item.transition.to?.let { currentConfig.onRetryTransition(it) }
                            },
                            onTap = { currentConfig.onToggleMenu() },
                            onCardClick = {
                                val targetChapter = item.transition.to?.chapter
                                if (targetChapter != null) {
                                    val navTarget =
                                        if (item.transition is ChapterTransition.Prev) {
                                            ChapterNavTarget.End
                                        } else {
                                            ChapterNavTarget.Start
                                        }
                                    currentConfig.onNavigateToChapter?.invoke(
                                        targetChapter,
                                        navTarget,
                                    )
                                }
                            },
                            modifier =
                                gapModifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = maxHeight / 2)
                                    .padding(
                                        top =
                                            if (
                                                item.transition is ChapterTransition.Prev &&
                                                    item.transition.to == null
                                            ) {
                                                64.dp + 24.dp
                                            } else {
                                                8.dp
                                            },
                                        bottom = 32.dp,
                                    ),
                        )
                    }
                }
            }
        }
    }
}

/** The part of the list a reader sees: from [start] to [end], and the items in between. */
private class ListScreen(val items: List<LazyListItemInfo>, val start: Int, val end: Int)

/** On a stage the list is longer than the screen by its padding at both ends. What lies there is not being read. */
private fun LazyListLayoutInfo.onScreen(onStage: Boolean): ListScreen {
    if (!onStage) return ListScreen(visibleItemsInfo, viewportStartOffset, viewportEndOffset)
    val end = viewportEndOffset - afterContentPadding
    return ListScreen(visibleItemsInfo.filter { it.offset + it.size > 0 && it.offset < end }, 0, end)
}

internal fun isSameChapter(a: ReaderChapter, b: ReaderChapter): Boolean =
    modelIsSameChapter(a, b)

internal fun areTransitionsEquivalent(
    a: ChapterTransition,
    b: ChapterTransition,
): Boolean = modelAreTransitionsEquivalent(a, b)

internal fun areItemsEquivalent(a: ReaderUiItem, b: ReaderUiItem): Boolean = a.isEquivalentTo(b)

/** A webtoon list item, whether it gets a page gap below it, and its precomputed LazyColumn key. */
internal data class WebtoonListEntry(
    val item: ReaderUiItem,
    val hasGapBelow: Boolean,
    val key: String = item.key("webtoon"),
)

/**
 * Every item gets a page gap below it except the last one and a slice that continues into the next
 * slice of the same tall page, so a split page reads as one image.
 */
internal fun List<ReaderUiItem>.toWebtoonListEntries(): List<WebtoonListEntry> =
    mapIndexed { index, item ->
        val next = getOrNull(index + 1)
        WebtoonListEntry(
            item = item,
            hasGapBelow = next != null && !item.continuesInto(next),
            key = item.key("webtoon"),
        )
    }

/**
 * Finds the contiguous index range `[first, last]` belonging to [activeChapterId] in [items]
 * without allocating an intermediate list. Memoized once per item-list/chapter change rather than
 * recomputed on every scroll frame.
 */
internal fun computeActiveChapterRange(
    items: List<ReaderUiItem>,
    activeChapterId: Long?,
): IntRange? {
    if (activeChapterId == null || items.isEmpty()) return null
    var first = -1
    var last = -1
    for (idx in items.indices) {
        val page =
            when (val item = items[idx]) {
                is ReaderUiItem.Page -> item.page
                is ReaderUiItem.SplitPage -> item.page
                is ReaderUiItem.Transition -> null
            }
        if (page?.chapter?.chapter?.id == activeChapterId) {
            if (first == -1) first = idx
            last = idx
        }
    }
    return if (first != -1) first..last else null
}

internal fun calculateWebtoonAspectHorizontalPadding(
    maxWidth: Dp,
    maxHeight: Dp,
    desiredRatio: Float,
): Dp {
    if (desiredRatio <= 0f || maxWidth <= 0.dp || maxHeight <= 0.dp) return 0.dp
    val screenRatio = maxWidth / maxHeight
    if (screenRatio <= desiredRatio) return 0.dp
    return ((maxWidth - maxHeight * desiredRatio) / 2f).coerceAtLeast(0.dp)
}

internal fun calculateEffectiveContentPadding(
    sidePadding: Dp,
    sidePaddingPercent: Float,
    maxWidth: Dp,
    contentPadding: PaddingValues,
    layoutDirection: LayoutDirection,
    aspectRatioPadding: Dp = 0.dp,
    /** Laid out beyond both ends of the screen; as padding it moves no page. */
    overscan: Dp = 0.dp,
): PaddingValues {
    val horizontalPadding =
        (if (sidePadding > 0.dp) {
            sidePadding
        } else {
            maxWidth * sidePaddingPercent
        }) + aspectRatioPadding
    return PaddingValues(
        start = horizontalPadding + contentPadding.calculateStartPadding(layoutDirection),
        end = horizontalPadding + contentPadding.calculateEndPadding(layoutDirection),
        top = contentPadding.calculateTopPadding() + overscan,
        bottom = contentPadding.calculateBottomPadding() + overscan,
    )
}

internal suspend fun executeWebtoonNavCommand(
    command: ReaderNavCommand,
    lazyListState: LazyListState,
    items: List<ReaderUiItem>,
    config: WebtoonViewerConfigUiModel,
    scrollAnchorState: ScrollAnchorState,
    zoomScale: Float = 1f,
    onStage: Boolean = false,
    /** Hears of a place inside a page whose height is not known yet, so it can be found later. */
    onUnknownHeight: (KeptStripPlace) -> Unit = {},
) {
    try {
        when (command) {
            is ReaderNavCommand.ScrollToItem -> {
                val target = command.itemIndex.coerceIn(0, items.lastIndex)
                if (command.animated && config.animatedTransitions) {
                    lazyListState.animateScrollToItem(target)
                } else {
                    lazyListState.scrollToItem(target)
                }
                items.getOrNull(target)?.let {
                    scrollAnchorState.item = it
                    scrollAnchorState.offset = 0
                }
            }
            is ReaderNavCommand.ScrollToPage -> {
                val targetChapterId = command.chapterId ?: config.activeChapterId
                val target =
                    resolveItemIndexForPage(items, targetChapterId, command.pageIndex)
                        ?: command.pageIndex.coerceIn(0, items.lastIndex)
                if (command.animated && config.animatedTransitions) {
                    lazyListState.animateScrollToItem(target)
                } else {
                    lazyListState.scrollToItem(target)
                }
                items.getOrNull(target)?.let {
                    scrollAnchorState.item = it
                    scrollAnchorState.offset = 0
                }
            }
            is ReaderNavCommand.SnapToPage -> {
                val targetChapterId = command.chapterId ?: config.activeChapterId
                val snapTarget = resolveWebtoonSnapTarget(
                    items = items,
                    chapterId = targetChapterId,
                    pageIndex = command.pageIndex,
                    inPageFraction = command.inPageFraction,
                )
                val target =
                    snapTarget?.itemIndex
                        ?: resolveItemIndexForPage(items, targetChapterId, command.pageIndex)
                        ?: command.pageIndex.coerceIn(0, items.lastIndex)
                val chunkFraction = snapTarget?.chunkFraction ?: command.inPageFraction.coerceIn(0f, 0.999f)
                var appliedOffset = 0
                if (chunkFraction <= 0.001f) {
                    lazyListState.scrollToItem(target)
                } else {
                    val visible = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                    if (visible != null && visible.size > 0) {
                        appliedOffset = (chunkFraction * visible.size).roundToInt()
                        lazyListState.scrollToItem(target, appliedOffset)
                    } else {
                        lazyListState.scrollToItem(target, 0)
                        if (currentCoroutineContext()[MonotonicFrameClock] != null) {
                            withFrameNanos { }
                            val measured =
                                lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.size ?: 0
                            if (measured > 0) {
                                appliedOffset = (chunkFraction * measured).roundToInt()
                                lazyListState.scrollToItem(target, appliedOffset)
                            }
                        }
                    }
                }
                items.getOrNull(target)?.let {
                    scrollAnchorState.item = it
                    scrollAnchorState.offset = appliedOffset
                    val chapterId = it.chapterId
                    if (snapTarget != null && chapterId != null && chunkFraction > 0.001f && it.ratio() <= 0f) {
                        onUnknownHeight(KeptStripPlace(chapterId, command.pageIndex, command.inPageFraction))
                    }
                }
            }
            is ReaderNavCommand.StepPage -> {
                val screen = lazyListState.layoutInfo.onScreen(onStage)
                val delta = calculateWebtoonStepDelta(screen.end - screen.start)
                val scrollAmount = if (command.forward) delta else -delta
                val effectiveScrollAmount = calculateEffectiveScrollAmount(scrollAmount, zoomScale)
                if (config.animatedTransitions) {
                    lazyListState.animateScrollBy(effectiveScrollAmount)
                } else {
                    lazyListState.scrollBy(effectiveScrollAmount)
                }
            }
            is ReaderNavCommand.ScrollByDelta -> {
                val scrollAmount = calculateEffectiveScrollAmount(command.delta, zoomScale)
                if (config.animatedTransitions) {
                    lazyListState.animateScrollBy(scrollAmount)
                } else {
                    lazyListState.scrollBy(scrollAmount)
                }
            }
        }
    } catch (_: CancellationException) {
        // Scroll command interrupted by user gesture or next navigation
    }
}

internal fun calculateWebtoonStepDelta(viewportHeight: Int): Float =
    if (viewportHeight > 0) viewportHeight * 0.9f else 500f

internal fun calculateEffectiveScrollAmount(scrollAmount: Float, zoomScale: Float): Float =
    if (zoomScale > 0f) scrollAmount / zoomScale else scrollAmount

private data class WebtoonProgressSnapshot(
    val progressMilli: Int,
    val viewportCenti: Int,
    val pageIndex: Int,
    val inPageMilli: Int,
)

internal data class WebtoonSnapTarget(
    val itemIndex: Int,
    val chunkFraction: Float,
)

internal data class WebtoonSubPageState(
    val pageIndex: Int,
    val inPageFraction: Float,
)

internal fun resolveWebtoonSnapTarget(
    items: List<ReaderUiItem>,
    chapterId: Long?,
    pageIndex: Int,
    inPageFraction: Float,
): WebtoonSnapTarget? {
    val firstMatchChapterId = if (chapterId != null && chapterId > 0L) {
        chapterId
    } else {
        items.firstNotNullOfOrNull { item ->
            when (item) {
                is ReaderUiItem.Page -> item.page.chapter.chapter.id.takeIf { item.page.index == pageIndex }
                is ReaderUiItem.SplitPage -> item.page.chapter.chapter.id.takeIf { item.page.index == pageIndex }
                is ReaderUiItem.Transition -> null
            }
        } ?: return null
    }
    val matchingIndices = items.indices.filter { idx ->
        when (val item = items[idx]) {
            is ReaderUiItem.Page ->
                item.page.chapter.chapter.id == firstMatchChapterId && item.page.index == pageIndex
            is ReaderUiItem.SplitPage ->
                item.page.chapter.chapter.id == firstMatchChapterId && item.page.index == pageIndex
            is ReaderUiItem.Transition -> false
        }
    }
    if (matchingIndices.isEmpty()) return null
    val clamped = inPageFraction.coerceIn(0f, 0.999f)
    if (matchingIndices.size == 1) {
        return WebtoonSnapTarget(itemIndex = matchingIndices.first(), chunkFraction = clamped)
    }
    val split = dev.errnolink.tsuzuki.ui.reader.resolveSplitSubPageTarget(clamped, matchingIndices.size)
    return WebtoonSnapTarget(
        itemIndex = matchingIndices[split.chunkIndex],
        chunkFraction = split.chunkFraction,
    )
}

internal fun resolveWebtoonSubPageState(
    items: List<ReaderUiItem>,
    itemIndex: Int,
    itemOffsetPx: Int,
    itemSizePx: Int,
): WebtoonSubPageState? {
    return when (val item = items.getOrNull(itemIndex)) {
        is ReaderUiItem.Page -> {
            val frac = (-itemOffsetPx.toFloat() / itemSizePx.coerceAtLeast(1)).coerceIn(0f, 0.999f)
            WebtoonSubPageState(item.page.index, frac)
        }
        is ReaderUiItem.SplitPage -> {
            // Runs for every scrolled frame. The slices of a page stand side by side, so only they are
            // looked at and not the whole list.
            val pageIndex = item.page.index
            val chapterId = item.page.chapter.chapter.id
            fun isSlice(index: Int): Boolean {
                val page = (items.getOrNull(index) as? ReaderUiItem.SplitPage)?.page ?: return false
                return page.index == pageIndex && page.chapter.chapter.id == chapterId
            }
            var first = itemIndex
            while (isSlice(first - 1)) first--
            var last = itemIndex
            while (isSlice(last + 1)) last++
            val chunkFrac = (-itemOffsetPx.toFloat() / itemSizePx.coerceAtLeast(1)).coerceIn(0f, 1f)
            WebtoonSubPageState(
                pageIndex = pageIndex,
                inPageFraction = dev.errnolink.tsuzuki.ui.reader.resolveSplitInPageFraction(
                    chunkIndex = itemIndex - first,
                    totalChunks = last - first + 1,
                    chunkFraction = chunkFrac,
                ),
            )
        }
        else -> null
    }
}
