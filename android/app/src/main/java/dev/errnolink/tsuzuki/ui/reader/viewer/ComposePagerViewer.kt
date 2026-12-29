// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): org/nekomanga/presentation/screens/reader/viewer/ComposePagerViewer.kt
package dev.errnolink.tsuzuki.ui.reader.viewer

import android.graphics.PointF
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransition
import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransitionUiModel
import dev.errnolink.tsuzuki.reader.engine.model.ReaderNavCommand
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import dev.errnolink.tsuzuki.reader.engine.viewer.ViewerNavigation
import dev.errnolink.tsuzuki.reader.engine.viewer.pager.PagerPanDelegate
import dev.errnolink.tsuzuki.reader.engine.viewer.pager.PagerScrollAnchorResolver
import dev.errnolink.tsuzuki.reader.engine.viewer.pager.tryStepPan
import dev.errnolink.tsuzuki.ui.reader.stage.LocalReaderStage
import dev.errnolink.tsuzuki.ui.reader.stage.LocalStagePageSlot
import dev.errnolink.tsuzuki.ui.reader.stage.rememberStageAtRest
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import dev.errnolink.tsuzuki.ui.reader.stage.StagePageSlot
import dev.errnolink.tsuzuki.ui.reader.stage.StageSideShare
import dev.errnolink.tsuzuki.ui.reader.stage.stagePage
import dev.errnolink.tsuzuki.ui.reader.stage.stageRoom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

internal class PagerLayoutSyncAnchor(
    items: List<ReaderUiItem>,
    chapterId: Long?,
    index: Int,
) {
    var items = items
        private set
    var chapterId = chapterId
        private set
    var index = index
        private set
    private var active = items.getOrNull(index)
    private var silent = false

    /** [movingTo] is the place in the old list a page turn or jump still under way ends at. */
    fun replace(
        next: List<ReaderUiItem>,
        config: PagerViewerConfigUiModel,
        pendingTarget: Int?,
        movingTo: Int? = null,
    ): Int {
        if (movingTo != null && movingTo != index && movingTo in items.indices) {
            index = movingTo
            active = items[movingTo]
        }
        val chapterChanged = config.activeChapterId != chapterId
        val target = when {
            pendingTarget != null -> pendingTarget
            chapterChanged -> config.initialIndex.takeIf { it in next.indices }
                ?: PagerScrollAnchorResolver.resolveChapterBoundaryIndex(
                    next, config.activeChapterId, config.isRtl && !config.isVertical,
                ) ?: 0
            else -> PagerScrollAnchorResolver.resolveReanchorTarget(
                items = next,
                lastActiveItem = active,
                currentVisibleIndex = index,
                previousItems = items,
                isRtl = config.isRtl && !config.isVertical,
                activeChapterId = active?.chapterId ?: chapterId,
            )?.index ?: index.coerceIn(next.indices)
        }
        items = next
        chapterId = config.activeChapterId
        index = target
        silent = !chapterChanged && pendingTarget == null
        val shown = next[target]
        val kept = active
        active = if (silent && kept is ReaderUiItem.Page && shown is ReaderUiItem.Page &&
            shown.extraPage?.isFromSamePage(kept.page) == true
        ) {
            ReaderUiItem.Page(shown.extraPage)
        } else {
            shown
        }
        return target
    }

    /** After a rebuild the page kept from before stays the anchor, also when it is the second of a pair. */
    fun select(visibleIndex: Int) {
        if (!silent || visibleIndex != index) {
            index = visibleIndex
            active = items[visibleIndex]
        }
        silent = false
    }

    companion object {
        fun saver(items: List<ReaderUiItem>, chapterId: Long?) = listSaver<PagerLayoutSyncAnchor, Any>(
            save = {
                val item = it.active
                when (item) {
                    is ReaderUiItem.Transition -> listOf(item.transition.from.chapter.id, item.transition is ChapterTransition.Next)
                    is ReaderUiItem.Page -> listOf(item.page.chapter.chapter.id, item.pageIndex, item.page.firstHalf == false)
                    else -> emptyList()
                }
            },
            restore = { saved ->
                if (chapterId != saved[0]) return@listSaver null
                val place = saved[1]
                val target = items.indexOfFirst { item ->
                    when (place) {
                        is Boolean -> item is ReaderUiItem.Transition && (item.transition is ChapterTransition.Next) == place
                        is Int -> item is ReaderUiItem.Page && item.chapterId == chapterId &&
                            (item.extraPage?.index == place || item.pageIndex == place &&
                                (item.page.firstHalf == null || (item.page.firstHalf == false) == saved[2]))
                        else -> false
                    }
                }
                if (target < 0) return@listSaver null
                PagerLayoutSyncAnchor(items, chapterId, target).apply {
                    val shown = items[target]
                    if (shown is ReaderUiItem.Page && place is Int) {
                        shown.extraPage?.takeIf { it.index == place }?.let { active = ReaderUiItem.Page(it) }
                    }
                    silent = true
                }
            },
        )
    }
}

/**
 * Pure stateless Jetpack Compose viewer for paginated reading (horizontal LTR/RTL or vertical).
 * Decoupled from legacy View models, DownloadManager, and Service Locators.
 */
@Composable
fun ComposePagerViewer(
    items: List<ReaderUiItem>,
    config: PagerViewerConfigUiModel,
    onActiveItemChanged: (Int) -> Unit,
    onPageSelected: (ReaderPage, Boolean) -> Unit,
    onTransitionSelected: (ChapterTransition) -> Unit,
    modifier: Modifier = Modifier,
    navCommands: Flow<ReaderNavCommand>? = null,
    isNavigating: Boolean = false,
) {
    if (items.isEmpty()) return
    val saver = remember(items, config.activeChapterId) { PagerLayoutSyncAnchor.saver(items, config.activeChapterId) }
    val layoutAnchor = rememberSaveable(saver = saver) {
        PagerLayoutSyncAnchor(items, config.activeChapterId, config.initialIndex.coerceIn(items.indices))
    }
    val pageCount by rememberUpdatedState(items.size)
    val pagerState = remember { PagerState(currentPage = layoutAnchor.index) { pageCount } }
    var pendingNavCommand by remember { mutableStateOf<ReaderNavCommand?>(null) }

    val currentItems by rememberUpdatedState(items)
    val currentConfig by rememberUpdatedState(config)
    val currentIsNavigating by rememberUpdatedState(isNavigating)

    var activePanDelegate by remember { mutableStateOf<PagerPanDelegate?>(null) }
    val pageItemConfig =
        remember(currentConfig) {
            currentConfig.copy(
                onActivePanDelegateChanged = { delegate, active ->
                    if (active) {
                        activePanDelegate = delegate
                    } else if (activePanDelegate == delegate) {
                        activePanDelegate = null
                    }
                    currentConfig.onActivePanDelegateChanged?.invoke(delegate, active)
                }
            )
        }

    suspend fun executeNavCommand(command: ReaderNavCommand): Boolean {
        return executeNavCommand(
            command = command,
            pagerState = pagerState,
            items = currentItems,
            config = currentConfig,
            panDelegate = activePanDelegate,
        )
    }

    // 1. Immediate pre-measure re-anchor during composition to eliminate 1-frame flashes
    if (items !== layoutAnchor.items || config.activeChapterId != layoutAnchor.chapterId) {
        val pending = pendingNavCommand
        val pendingTarget =
            when (pending) {
                is ReaderNavCommand.SnapToPage ->
                    resolveItemIndexForPage(
                        items,
                        pending.chapterId ?: config.activeChapterId,
                        pending.pageIndex,
                    )
                is ReaderNavCommand.ScrollToPage ->
                    resolveItemIndexForPage(
                        items,
                        pending.chapterId ?: config.activeChapterId,
                        pending.pageIndex,
                    )
                is ReaderNavCommand.ScrollToItem -> pending.itemIndex.takeIf { it in items.indices }
                else -> null
            }

        if (pendingTarget != null) pendingNavCommand = null
        // The pager cuts its goal to the new page count, so a goal past the end of a shorter list is unknown.
        val goal = pagerState.targetPage
            .takeUnless { items.size < layoutAnchor.items.size && it == items.lastIndex }
            ?: pagerState.currentPage
        val movingTo = goal.takeIf { pagerState.isScrollInProgress }
        val target = layoutAnchor.replace(items, config, pendingTarget, movingTo)
        // A move that already ends at the right place goes on.
        if (target != (movingTo ?: pagerState.currentPage)) pagerState.requestScrollToPage(target)
    }

    LaunchedEffect(items, config.activeChapterId) {
        val pending = pendingNavCommand ?: return@LaunchedEffect
        if (executeNavCommand(pending)) pendingNavCommand = null
    }

    // 3. Consume unidirectional programmatic navigation commands
    LaunchedEffect(navCommands) {
        navCommands?.collect { command ->
            try {
                if (!executeNavCommand(command)) {
                    pendingNavCommand = command
                } else {
                    pendingNavCommand = null
                }
            } catch (_: CancellationException) {
                // Interruption must never terminate the navCommands collector
            }
        }
    }

    // 4. Safety watchdog: clear stale pending navigation command after timeout
    LaunchedEffect(pendingNavCommand, currentIsNavigating) {
        if (pendingNavCommand != null) {
            if (currentIsNavigating) {
                // Generous 60-second safety backstop while a chapter is actively loading/settling
                // so slow network or disk loading does not prematurely drop valid user navigation
                // commands.
                delay(60000L)
                pendingNavCommand = null
            } else {
                // If viewer is idle and navigation was not consumed within 10s, clear stale command
                delay(10000L)
                pendingNavCommand = null
            }
        }
    }

    // 5. Invalidate deferred navigation if user manually intervenes by swiping
    LaunchedEffect(pagerState.isScrollInProgress) {
        if (pagerState.isScrollInProgress && !currentIsNavigating && pendingNavCommand != null) {
            pendingNavCommand = null
        }
    }

    // 6. Track active page changes, dispatch selections, and trigger threshold preloads
    LaunchedEffect(pagerState, items, config.activeChapterId) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { pageIndex ->
                if (items !== layoutAnchor.items) return@collect
                val item = items.getOrNull(pageIndex) ?: return@collect
                layoutAnchor.select(pageIndex)
                onActiveItemChanged(pageIndex)

                when (item) {
                    is ReaderUiItem.Page -> {
                        onPageSelected(item.page, item.extraPage != null)
                        val pages = item.page.chapter.pages
                        if (
                            pages != null &&
                                item.page.chapter.chapter.id == currentConfig.activeChapterId
                        ) {
                            val threshold = maxOf(5, currentConfig.preloadPageAmount)
                            if (pages.size - item.page.number < threshold) {
                                val nextTransition =
                                    currentItems.firstOrNull {
                                        it is ReaderUiItem.Transition &&
                                            it.transition is ChapterTransition.Next
                                    } as? ReaderUiItem.Transition
                                nextTransition?.transition?.to?.let {
                                    currentConfig.onRequestPreloadChapter?.invoke(it)
                                }
                            }
                            if (item.page.number <= threshold) {
                                val prevTransition =
                                    currentItems.firstOrNull {
                                        it is ReaderUiItem.Transition &&
                                            it.transition is ChapterTransition.Prev
                                    } as? ReaderUiItem.Transition
                                prevTransition?.transition?.to?.let {
                                    currentConfig.onRequestPreloadChapter?.invoke(it)
                                }
                            }
                        }
                    }
                    is ReaderUiItem.SplitPage -> onPageSelected(item.page, false)
                    is ReaderUiItem.Transition -> {
                        onTransitionSelected(item.transition)
                        item.transition.to?.let { config.onRequestPreloadChapter?.invoke(it) }
                    }
                }
            }
    }

    val stage = LocalReaderStage.current
    val density = LocalDensity.current
    val thresholdPx = with(density) { 48.dp.toPx() }

    val flingBehavior =
        if (config.animatedTransitions) {
            PagerDefaults.flingBehavior(state = pagerState)
        } else {
            PagerDefaults.flingBehavior(
                state = pagerState,
                snapAnimationSpec = snap(),
            )
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .then(if (stage == null) Modifier.background(config.backgroundColor) else Modifier)
                .pagerOverscrollNavigation(
                    pagerState = pagerState,
                    isRtl = config.isRtl,
                    isVertical = config.isVertical,
                    items = items,
                    thresholdPx = thresholdPx,
                    isNavigating = currentIsNavigating,
                    onNavigateToChapter = { ch, target ->
                        config.onNavigateToChapter?.invoke(ch, target)
                    },
                )
    ) {
        if (config.isVertical) {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1,
                flingBehavior = flingBehavior,
                key = { index -> items.getOrNull(index)?.key("pager") ?: "pager_null_$index" },
            ) { index ->
                val item = items.getOrNull(index) ?: return@VerticalPager
                val isActive by remember(pagerState, index) { derivedStateOf { index == pagerState.currentPage } }
                StagedPage(stage, pagerState, index, item.key("pager"), config.isVertical) { staged ->
                    PagerItemContent(
                        item = item,
                        config = pageItemConfig,
                        isActive = isActive,
                        modifier = staged,
                    )
                }
            }
        } else {
            // With a stage the neighbours stand in the room beside the page, so they are loaded by being there.
            val room = if (stage != null) (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * StageSideShare).dp else 0.dp
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().then(if (stage != null) Modifier.stageRoom(room) else Modifier),
                contentPadding = PaddingValues(horizontal = room),
                beyondViewportPageCount = if (stage != null) 0 else 1,
                flingBehavior = flingBehavior,
                key = { index -> items.getOrNull(index)?.key("pager") ?: "pager_null_$index" },
            ) { index ->
                val item = items.getOrNull(index) ?: return@HorizontalPager
                val isActive by remember(pagerState, index) { derivedStateOf { index == pagerState.currentPage } }
                StagedPage(stage, pagerState, index, item.key("pager"), config.isVertical) { staged ->
                    PagerItemContent(
                        item = item,
                        config = pageItemConfig,
                        isActive = isActive,
                        modifier = staged,
                    )
                }
            }
        }
    }
}

/** Tsuzuki: on a stage every page is a card of its own; other readers get the page as it is. */
@Composable
private fun StagedPage(
    stage: ReaderStageState?,
    pagerState: PagerState,
    index: Int,
    key: Any,
    vertical: Boolean,
    page: @Composable (Modifier) -> Unit,
) {
    if (stage == null) {
        page(Modifier)
        return
    }
    val slot = remember(stage, key) { StagePageSlot() }
    val isCurrent by remember(pagerState, index) { derivedStateOf { index == pagerState.currentPage } }
    if (isCurrent) SideEffect { stage.slot = slot }
    val rest = rememberStageAtRest(stage)
    CompositionLocalProvider(LocalStagePageSlot provides slot) {
        page(Modifier.stagePage(stage, slot, pagerState, index, vertical, rest))
    }
}

@Composable
private fun PagerItemContent(
    item: ReaderUiItem,
    config: PagerViewerConfigUiModel,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    when (item) {
        is ReaderUiItem.Page -> {
            PagerPageItem(
                page = item.page,
                config = config,
                extraPage = item.extraPage,
                modifier = modifier,
                isActive = isActive,
            )
        }
        is ReaderUiItem.SplitPage -> {
            PagerPageItem(
                page = item.page,
                config = config,
                modifier = modifier,
                isActive = isActive,
            )
        }
        is ReaderUiItem.Transition -> {
            val uiModel = item.transitionUiModel ?: ChapterTransitionUiModel.from(item.transition)
            ReaderTransitionPage(
                uiModel = uiModel,
                onRetry = { item.transition.to?.let { config.onRetryTransition(it) } },
                onTap = { pos: PointF ->
                    val navigator = config.navigator
                    when (navigator.getAction(pos)) {
                        ViewerNavigation.NavigationRegion.MENU -> config.onToggleMenu()
                        ViewerNavigation.NavigationRegion.NEXT -> {
                            if (config.menuVisible) config.onToggleMenu()
                            config.onNavigateAdjacent(true)
                        }
                        ViewerNavigation.NavigationRegion.PREV -> {
                            if (config.menuVisible) config.onToggleMenu()
                            config.onNavigateAdjacent(false)
                        }
                        ViewerNavigation.NavigationRegion.RIGHT -> {
                            if (config.menuVisible) config.onToggleMenu()
                            if (config.isRtl) {
                                config.onNavigateAdjacent(false)
                            } else {
                                config.onNavigateAdjacent(true)
                            }
                        }
                        ViewerNavigation.NavigationRegion.LEFT -> {
                            if (config.menuVisible) config.onToggleMenu()
                            if (config.isRtl) {
                                config.onNavigateAdjacent(true)
                            } else {
                                config.onNavigateAdjacent(false)
                            }
                        }
                    }
                },
                modifier = modifier.fillMaxSize(),
            )
        }
    }
}

internal fun resolveItemIndexForPage(
    items: List<ReaderUiItem>,
    targetChapterId: Long?,
    pageIndex: Int,
): Int? {
    if (items.isEmpty()) return null

    // 1. Try to match the exact page within the specified chapter
    if (targetChapterId != null && targetChapterId > 0) {
        val chapterMatch = items.indexOfFirst { item ->
            when (item) {
                is ReaderUiItem.Page -> {
                    item.chapterId == targetChapterId &&
                        (item.pageIndex == pageIndex || item.extraPage?.index == pageIndex)
                }
                is ReaderUiItem.SplitPage -> {
                    item.chapterId == targetChapterId && item.pageIndex == pageIndex
                }
                else -> false
            }
        }
        if (chapterMatch != -1) return chapterMatch

        // When a targetChapterId is specified, never fall through to match other chapters
        // or clamp across all items. Doing so would navigate to a completely wrong chapter.
        return null
    }

    // 2. Fallback (only when no specific chapter was targeted): match by page index across items
    val pageMatch = items.indexOfFirst { item ->
        when (item) {
            is ReaderUiItem.Page ->
                item.pageIndex == pageIndex || item.extraPage?.index == pageIndex
            is ReaderUiItem.SplitPage -> item.pageIndex == pageIndex
            else -> false
        }
    }
    if (pageMatch != -1) return pageMatch

    // 3. Fallback: clamp within bounds
    return pageIndex.coerceIn(0, items.lastIndex)
}

internal fun resolveTransitionIndexForChapter(
    items: List<ReaderUiItem>,
    targetChapterId: Long?,
): Int? {
    if (targetChapterId == null || targetChapterId <= 0L || items.isEmpty()) return null
    val index = items.indexOfFirst { item ->
        item is ReaderUiItem.Transition && item.transition.to?.chapter?.id == targetChapterId
    }
    return if (index != -1) index else null
}

internal suspend fun executeNavCommand(
    command: ReaderNavCommand,
    pagerState: PagerState,
    items: List<ReaderUiItem>,
    config: PagerViewerConfigUiModel,
    panDelegate: PagerPanDelegate? = null,
): Boolean {
    try {
        when (command) {
            is ReaderNavCommand.ScrollToItem -> {
                val target = command.itemIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
                if (target in items.indices && pagerState.currentPage != target) {
                    if (command.animated && config.animatedTransitions) {
                        pagerState.animateScrollToPage(
                            page = target,
                            animationSpec =
                                tween(durationMillis = 250, easing = FastOutSlowInEasing),
                        )
                    } else {
                        pagerState.scrollToPage(target)
                    }
                }
                return true
            }
            is ReaderNavCommand.ScrollToPage -> {
                val targetChapterId = command.chapterId ?: config.activeChapterId
                val target = resolveItemIndexForPage(items, targetChapterId, command.pageIndex)
                if (target != null) {
                    if (target in items.indices && pagerState.currentPage != target) {
                        if (command.animated && config.animatedTransitions) {
                            pagerState.animateScrollToPage(
                                page = target,
                                animationSpec =
                                    tween(durationMillis = 250, easing = FastOutSlowInEasing),
                            )
                        } else {
                            pagerState.scrollToPage(target)
                        }
                    }
                    return true
                } else {
                    val transitionIndex = resolveTransitionIndexForChapter(items, targetChapterId)
                    if (transitionIndex != null && pagerState.currentPage != transitionIndex) {
                        if (command.animated && config.animatedTransitions) {
                            pagerState.animateScrollToPage(
                                page = transitionIndex,
                                animationSpec =
                                    tween(durationMillis = 250, easing = FastOutSlowInEasing),
                            )
                        } else {
                            pagerState.scrollToPage(transitionIndex)
                        }
                    }
                    return false
                }
            }
            is ReaderNavCommand.SnapToPage -> {
                val targetChapterId = command.chapterId ?: config.activeChapterId
                val target = resolveItemIndexForPage(items, targetChapterId, command.pageIndex)
                if (target != null) {
                    if (target in items.indices && pagerState.currentPage != target) {
                        pagerState.scrollToPage(target)
                    }
                    return true
                } else {
                    val transitionIndex = resolveTransitionIndexForChapter(items, targetChapterId)
                    if (transitionIndex != null && pagerState.currentPage != transitionIndex) {
                        pagerState.scrollToPage(transitionIndex)
                    }
                    return false
                }
            }
            is ReaderNavCommand.StepPage -> {
                if (config.navigateToPan && panDelegate != null) {
                    val panned =
                        panDelegate.tryStepPan(
                            isVertical = config.isVertical,
                            isRtl = config.isRtl,
                            forward = command.forward,
                        )
                    if (panned) return true
                }

                val step =
                    if (config.isRtl && !config.isVertical) {
                        if (command.forward) -1 else 1
                    } else {
                        if (command.forward) 1 else -1
                    }
                val target = pagerState.currentPage + step
                if (target in items.indices) {
                    if (config.animatedTransitions) {
                        pagerState.animateScrollToPage(
                            page = target,
                            animationSpec =
                                tween(durationMillis = 250, easing = FastOutSlowInEasing),
                        )
                    } else {
                        pagerState.scrollToPage(target)
                    }
                }
                return true
            }
            is ReaderNavCommand.ScrollByDelta -> return true
        }
    } catch (_: CancellationException) {
        // Scroll command was interrupted or superseded by another user gesture or navigation
        return true
    }
}
