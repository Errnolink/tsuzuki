package dev.errnolink.tsuzuki.ui.library

import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.ui.shell.LocalShellBottomPadding
import dev.errnolink.tsuzuki.ui.shell.selectionClearance
import dev.errnolink.tsuzuki.ui.shell.SelectionView
import dev.errnolink.tsuzuki.ui.shell.SelectionBar
import dev.errnolink.tsuzuki.ui.shell.SelectionAction
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.RotateCcw
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.Link
import dev.errnolink.tsuzuki.designsystem.Download
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.DragInteraction
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.ui.shell.LibraryPages
import dev.errnolink.tsuzuki.ui.shell.ShellSearch
import dev.errnolink.tsuzuki.ui.shell.lateralScrollTo
import dev.errnolink.tsuzuki.ui.shell.pageTitleHeight
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.merge

import android.content.res.Configuration
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import dev.errnolink.tsuzuki.designsystem.SlidersHorizontal
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.ui.library.QuickFilterItem
import dev.errnolink.tsuzuki.mangadex.ScanlatorFilterOption
import eu.kanade.tachiyomi.data.track.TrackerManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.foundation.layout.size
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.floatingNavigationScroll
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.designsystem.rememberTopBarSearch
import dev.errnolink.tsuzuki.ui.shell.LocalShellGlass
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import kotlin.math.ceil
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.errnolink.tsuzuki.designsystem.ContextMenu
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.LocalTopRoom
import dev.errnolink.tsuzuki.ui.shell.LocalPullPanel
import dev.errnolink.tsuzuki.ui.shell.LocalStatusLayer
import dev.errnolink.tsuzuki.ui.shell.PullPage
import dev.errnolink.tsuzuki.ui.shell.shade
import dev.errnolink.tsuzuki.ui.shell.StatusChipRoom
import dev.errnolink.tsuzuki.ui.shell.statusToastPadding
import dev.errnolink.tsuzuki.ui.states.CategoryEmptyState
import dev.errnolink.tsuzuki.ui.states.InCategoryEmptyState
import dev.errnolink.tsuzuki.ui.states.LibrarySearchEmptyState
import dev.errnolink.tsuzuki.ui.shell.ShellToasts
import eu.kanade.tachiyomi.ui.library.LibraryScreenModel
import eu.kanade.tachiyomi.ui.library.LibraryTab
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.presentation.core.util.collectAsState
import dev.errnolink.tsuzuki.ui.shell.CoverGround.Between
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import dev.errnolink.tsuzuki.ui.shell.tabPageWidth
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlin.math.abs
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun TsuzukiLibraryScreen(
    state: LibraryScreenModel.State,
    screenModel: LibraryScreenModel,
    toasts: ToastHostState?,
    onRefresh: () -> Unit,
    onOpen: (Long) -> Unit,
    onResume: (Long, Long) -> Unit,
    onBrowse: () -> Unit,
    onOpenDownloadQueue: () -> Unit,
    onOpenLibraryUpdateErrors: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenAbout: () -> Unit,
    selection: SelectionView?,
) {
    LifecycleResumeEffect(screenModel) {
        screenModel.setLibraryVisible(true)
        onPauseOrDispose { screenModel.setLibraryVisible(false) }
    }
    val colors = TsuzukiTheme.colors
    val motion = TsuzukiTheme.motion
    val density = LocalDensity.current
    val glass = LocalShellGlass.current ?: rememberGlassContext()
    var barHeight by remember { mutableStateOf(0.dp) }
    val clearance = selectionClearance(selection, barHeight)
    val preferences = remember { Injekt.get<LibraryPreferences>() }
    val displayMode by preferences.displayMode().collectAsState()
    val badges = state.tileBadges.asChosen(preferences)
    val orientation = LocalConfiguration.current.orientation
    val columnPreference = remember(orientation) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) preferences.landscapeColumns() else preferences.portraitColumns()
    }
    val columnCount by columnPreference.collectAsState()
    val widthClass = LocalWindowWidthClass.current
    val progressRing by remember { Injekt.get<dev.errnolink.tsuzuki.preference.TsuzukiPreferences>().libraryProgressRing() }.collectAsState()
    val gridEdge = if (displayMode == LibraryDisplayMode.List) TsuzukiTheme.spacing.gutter else TsuzukiLayout.gridEdge
    val pageWidth = tabPageWidth()
    val listColumns = if (fitsWide()) listColumns(pageWidth.value, density.fontScale) else 1
    val columns = when {
        displayMode == LibraryDisplayMode.List || columnCount > 0 -> libraryColumns(
            setting = columnCount,
            contentWidthDp = (pageWidth - gridEdge * 2).value,
            widthClass = widthClass,
            displayMode = displayMode,
            listColumns = listColumns,
        )
        else -> {
            // With large text a wide window has the room for covers under which a name keeps its words whole.
            val names = if (fitsWide()) density.fontScale.coerceIn(1f, 1.35f) else 1f
            StaggeredGridCells.Adaptive(dev.errnolink.tsuzuki.ui.next.NextLibraryAutoCellWidth(displayMode) * names)
        }
    }

    val categories = state.displayedCategories
    val incognitoPreference = remember { Injekt.get<BasePreferences>().incognitoMode() }
    val incognito by incognitoPreference.collectAsState()
    val downloadedOnlyPreference = remember { Injekt.get<BasePreferences>().downloadedOnly() }
    val downloadedOnly by downloadedOnlyPreference.collectAsState()
    val exhPreferences = remember { Injekt.get<exh.source.ExhPreferences>() }
    val galleries by remember { exhPreferences.isHentaiEnabled() }.collectAsState()
    val galleryAccount by remember { exhPreferences.enableExhentai() }.collectAsState()
    val favoritesSync = if (galleries && galleryAccount) rememberFavoritesSync() else null

    var filterMenuVisible by rememberSaveable { mutableStateOf(false) }
    val menuPullDownVisible by LibraryMenuPullDownState.isOpen.collectAsState()
    val searchQuery by ShellSearch.query.collectAsState()
    val shellScrollStates = LocalShellTabScrollStates.current


    // ── Pager ⇄ LibraryScreenModel.activeCategoryIndex ────────────────────────────
    val searchPages = categories
    val pagerState = rememberPagerState(initialPage = state.coercedActiveCategoryIndex) { searchPages.size.coerceAtLeast(1) }
    val currentPage by remember(pagerState) { derivedStateOf { pagerState.currentPage } }
    val settledPage by remember(pagerState) { derivedStateOf { pagerState.settledPage } }
    val latestActive by rememberUpdatedState(state.coercedActiveCategoryIndex)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (page != latestActive && page < categories.size) screenModel.updateActiveCategoryIndex(page)
        }
    }
    LaunchedEffect(state.coercedActiveCategoryIndex, searchPages.size) {
        val target = state.coercedActiveCategoryIndex
        if (target != pagerState.settledPage && !pagerState.isScrollInProgress && target < pagerState.pageCount) {
            pagerState.lateralScrollTo(target, motion.reduced)
        }
    }
    val scope = rememberCoroutineScope()
    val jumpTo: (Int) -> Unit = { index ->
        scope.launch {
            pagerState.lateralScrollTo(index, motion.reduced)
        }
    }
    val categoryTitle = remember { CategoryTitleState() }
    val coverSlide = rememberCoverSlide(pagerState)
    val pickCategory: (Int) -> Unit = { index ->
        categoryTitle.pick(index)
        scope.launch {
            try {
                coverSlide.slideTo(index, motion.reduced)
            } finally {
                categoryTitle.arrived(index)
            }
        }
    }
    val defaultCategoryLabel = stringResource(MR.strings.label_default)
    val categoryNames = remember(categories, defaultCategoryLabel) { categories.map { it.name.ifBlank { defaultCategoryLabel } } }
    LaunchedEffect(categories, currentPage) {
        LibraryPages.order = categoryOrder(currentPage, categories.size).map { LibraryPages.Page(categories[it].id, categoryNames[it]) }
    }
    LaunchedEffect(categories.map(Category::id)) {
        if (categories.isEmpty()) return@LaunchedEffect
        LibraryPages.wanted.filterNotNull().collect { id ->
            LibraryPages.wanted.value = null
            val index = categories.indexOfFirst { it.id == id }
            if (index >= 0) pickCategory(index)
        }
    }
    BackHandler(enabled = categoryTitle.open) { categoryTitle.close() }

    val searchLabel = stringResource(MR.strings.tsuzuki_search)
    // The search trigger lives in the floating tab bar's trailing circle; the field docks at the
    // bottom of the screen (the shell's bottom dock hosts the flight from that circle). Library
    // search scans every category by default — no category switcher inside the field.
    val librarySearch = rememberTopBarSearch(
        query = searchQuery.orEmpty(),
        onQueryChange = ShellSearch::open,
        placeholder = searchLabel,
        onSearch = { ShellSearch.submit(searchQuery.orEmpty()) },
        onClose = ShellSearch::close,
    )
    // A field that is open but still empty has no query, and has to survive a turned screen.
    var hadQuery by remember { mutableStateOf(false) }
    LaunchedEffect(searchQuery) {
        if (searchQuery != null) librarySearch.state.expand() else if (hadQuery) librarySearch.state.collapse()
        hadQuery = searchQuery != null
    }

    val collapseStateMachine = remember {
        LibraryTopRowStateMachine(
            collapseThreshold = with(density) { 8.dp.toPx() },
            hysteresis = with(density) { 24.dp.toPx() },
        )
    }

    // One grid state per category so each page keeps its own scroll position.
    fun gridStateFor(category: Category?): LazyStaggeredGridState =
        shellScrollStates.libraryGridStateFor(category?.id ?: -1L)
    LaunchedEffect(Unit) {
        HomeScreen.reselectEvents.collect { key ->
            if (key == LibraryTab.key) {
                gridStateFor(categories.getOrNull(currentPage)).scrollToItem(0)
            }
        }
    }

    // Collapse the header into the top row once the visible page scrolls.
    val currentGridState = gridStateFor(searchPages.getOrNull(coverSlide.onScreen(currentPage)))
    // Moving the covers means the reader is done with the names; so do search and selection.
    LaunchedEffect(currentGridState, pagerState) {
        merge(currentGridState.interactionSource.interactions, pagerState.interactionSource.interactions).collect {
            if (it is DragInteraction.Start) categoryTitle.close()
        }
    }
    LaunchedEffect(searchQuery == null, state.selectionMode) {
        if (searchQuery != null || state.selectionMode) categoryTitle.close()
    }
    LaunchedEffect(currentGridState) {
        snapshotFlow {
            Pair(currentGridState.firstVisibleItemIndex, currentGridState.firstVisibleItemScrollOffset.toFloat())
        }.collect { (index, offset) ->
            collapseStateMachine.onScroll(index, offset)
        }
    }
    val collapsed = collapseStateMachine.isCollapsed
    val topRampPx = remember(density) { with(density) { 24.dp.toPx() } }
    val scrolledUnderFractionProvider = remember(currentGridState, topRampPx, searchPages) {
        fun under(grid: LazyStaggeredGridState) = dev.errnolink.tsuzuki.ui.shell.scrolledUnderFraction(
            grid.firstVisibleItemIndex,
            grid.firstVisibleItemScrollOffset.toFloat(),
            topRampPx,
        )
        derivedStateOf {
            val beside = searchPages.getOrNull(coverSlide.beside())
            if (beside == null) {
                under(currentGridState)
            } else {
                // Two pages behind one title: the shade is there for as long as either of them needs it.
                val seen = (abs(pagerState.currentPageOffsetFraction) / HeaderHandover).coerceAtMost(1f)
                maxOf(under(currentGridState), under(gridStateFor(beside)) * seen)
            }
        }
    }
    // One for every category: a new one would compose the whole grid again in the middle of a swipe.
    val shownGrid by rememberUpdatedState(currentGridState)
    val coverGround = remember(pagerState, topRampPx) {
        dev.errnolink.tsuzuki.ui.shell.CoverGround(
            between = {
                when {
                    pagerState.currentPageOffsetFraction == 0f -> Between.Measure
                    shownGrid.firstVisibleItemIndex == 0 && shownGrid.firstVisibleItemScrollOffset < topRampPx / 2 -> Between.Bare
                    coverSlide.leaving -> Between.Stay
                    else -> Between.Measure
                }
            },
        ) { shownGrid.layoutInfo }
    }
    LaunchedEffect(collapsed) {
        if (collapsed) {
            filterMenuVisible = false
            if (menuPullDownVisible) LibraryMenuPullDownState.close()
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // A large screen gives the covers more air, under the bar and between their rows.
    val air = if (fitsWide() && !isLowScreen()) 10.dp else 0.dp
    val chromeHeight = statusTop + pageTitleHeight() + 8.dp + air
    val chromeTopForContent = chromeHeight
    // The widest column counts: the columns differ by a pixel, and a cover that much lower would take the next title out of its turn.
    val ground = if (!fitsWide()) null else with(density) {
        val room = (pageWidth - gridEdge * 2).roundToPx()
        ceil(with(columns) { density.calculateCrossAxisCellSizes(room, TsuzukiLayout.gridColumnGap.roundToPx()) }.max() * 1.5f).toInt()
    }

    val settledGridState = gridStateFor(categories.getOrNull(pagerState.settledPage))

    // The active-filter count badge for the top-right filter capsule (moved here from the old
    // bottom filter circle). LIB-05: counts every filter kind, not only the quick tri-states.
    val quickFilterStates = QuickFilterItem.entries.map { item ->
        item.getPreference(preferences).collectAsState().value
    }
    val badgeTrackers = remember { Injekt.get<TrackerManager>().loggedInTrackers() }
    val trackedFilterStates = badgeTrackers.map { service ->
        preferences.filterTracking(service.id.toInt()).collectAsState().value
    }
    val badgeLewd by preferences.filterLewd().collectAsState()
    val badgeIntervalCustom by preferences.filterIntervalCustom().collectAsState()
    val badgeCategoriesFiltered by preferences.filterCategories().collectAsState()
    val badgeCategoryInclude by preferences.filterCategoriesInclude().collectAsState()
    val badgeCategoryExclude by preferences.filterCategoriesExclude().collectAsState()
    val badgeScanlator by remember { ScanlatorFilterOption.observe() }.collectAsState(ScanlatorFilterOption.ANY)
    val filterActiveCount = activeFilterCount(
        LibraryMenuOptionsState(
            quickFilterStates = quickFilterStates,
            trackedStates = trackedFilterStates,
            lewd = badgeLewd,
            intervalCustom = badgeIntervalCustom,
            categoriesFiltered = badgeCategoriesFiltered,
            categoryIncludeIds = badgeCategoryInclude,
            categoryExcludeIds = badgeCategoryExclude,
            scanlatorMatchAll = badgeScanlator == ScanlatorFilterOption.ALL,
        ),
    )

    val pull = LocalPullPanel.current
    val menuLabel = stringResource(MR.strings.action_menu)
    val filterLabel = stringResource(MR.strings.action_filter)
    val pillCategory = categories.getOrNull(settledPage)
    val currentCategoryName = pillCategory?.name?.ifBlank { stringResource(MR.strings.label_default) } ?: stringResource(MR.strings.label_library)
    val currentCategoryCount = remember(state, pillCategory) {
        pillCategory?.let(state::getItemCountForCategory)
    }
    val screenWidth = pageWidth
    val changeCategoryLabel = stringResource(MR.strings.tsuzuki_change_category)
    val categoryCaption = currentCategoryCount?.let { pluralStringResource(MR.plurals.tsuzuki_num_titles, it, it) }
    dev.errnolink.tsuzuki.ui.shell.DeclareShellTop(
        title = "",
        glass = glass,
        scrolledUnderFraction = { scrolledUnderFractionProvider.value * pull.shade() },
        search = librarySearch,
        leadingKey = "library-category",
        leadingContent = {
                val chip = LocalStatusLayer.current?.note != null
                CategoryTitle(
                    names = categoryNames.ifEmpty { listOf(currentCategoryName) },
                    page = currentPage,
                    caption = categoryCaption,
                    state = categoryTitle,
                    under = { scrolledUnderFractionProvider.value * coverGround.share * pull.shade() },
                    swipe = { pagerState.currentPageOffsetFraction },
                    // What the bracket and the two buttons at the end leave.
                    maxNameWidth = (screenWidth - TsuzukiTheme.spacing.gutter * 2 - 130.dp - if (chip) StatusChipRoom else 0.dp).coerceAtLeast(96.dp),
                    openLabel = changeCategoryLabel,
                    onPick = pickCategory,
                )
        },
        // Top-right group: one glass capsule [filter][more]. Both stay live while the bottom
        // search field is up — nothing in the top row conflicts with it any more.
        actions = if (categoryTitle.open || categoryTitle.takesLine) {
            // The open names take the whole line, and so does a picked one until it is past the buttons.
            emptyList()
        } else {
            listOf(
                dev.errnolink.tsuzuki.ui.shell.ShellTopAction(
                    label = filterLabel,
                    icon = TsuzukiIcons.SlidersHorizontal,
                    onClick = {
                        LibraryMenuPullDownState.close()
                        filterMenuVisible = true
                    },
                    content = {
                        LibraryFilterIcon(filterActiveCount)
                        LibraryFilterMenu(
                            expanded = filterMenuVisible,
                            onDismissRequest = { filterMenuVisible = false },
                            category = searchPages.getOrNull(currentPage),
                            categories = categories,
                        )
                    },
                ),
                dev.errnolink.tsuzuki.ui.shell.ShellTopAction(
                    label = menuLabel,
                    icon = TsuzukiIcons.Ellipsis,
                    onClick = {
                        filterMenuVisible = false
                        LibraryMenuPullDownState.open()
                    },
                    content = {
                        Icon(TsuzukiIcons.Ellipsis, null, Modifier.size(22.dp), tint = colors.text)
                        LibraryMenuPullDown(
                            expanded = menuPullDownVisible,
                            incognito = incognito,
                            onToggleIncognito = { incognitoPreference.set(!incognito) },
                            downloadedOnly = downloadedOnly,
                            onToggleDownloadedOnly = { downloadedOnlyPreference.set(!downloadedOnly) },
                            onOpenDownloadQueue = onOpenDownloadQueue,
                            onOpenLibraryUpdateErrors = onOpenLibraryUpdateErrors,
                            onSyncFavorites = favoritesSync?.ask,
                            onOpenHelp = onOpenHelp,
                            onOpenSettings = onOpenSettings,
                            onOpenStats = onOpenStats,
                            onOpenAbout = onOpenAbout,
                            onDismissRequest = { LibraryMenuPullDownState.close() },
                        )
                    },
                ),
            )
        },
        inlineTitle = { 0f },
        edge = false,
        coverGround = coverGround,
        takesRow = categoryTitle.open || categoryTitle.takesLine,
        status = !categoryTitle.open && !categoryTitle.takesLine,
        selection = selection,
    )
    val topRoom = LocalTopRoom.current
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        val loadedLibraryBody: @Composable () -> Unit = {
            when {
                state.isLibraryEmpty && !state.searchQuery.isNullOrEmpty() -> LibraryMessage(chromeTopForContent, glass) {
                    LibrarySearchEmptyState(state.searchQuery)
                }
                state.isLibraryEmpty && state.hasActiveFilters -> LibraryMessage(chromeTopForContent, glass) {
                    LibrarySearchEmptyState(null)
                }
                state.isLibraryEmpty -> LibraryMessage(chromeTopForContent, glass) {
                    CategoryEmptyState(onBrowse)
                }
                else -> Box(
                    Modifier
                        .fillMaxSize()
                        .floatingNavigationScroll(glass)
                        .glassSource(glass),
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize().coverSlide(coverSlide),
                        key = { searchPages.getOrNull(it)?.id ?: -1L },
                    ) { page ->
                        val category = searchPages.getOrNull(page)
                        val items = remember(state.libraryData, state.groupedFavorites, category) {
                            category?.let(state::getItemsForCategory).orEmpty()
                        }
                        LazyVerticalStaggeredGrid(
                            flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
                            columns = columns,
                            state = gridStateFor(category),
                            modifier = Modifier.fillMaxSize().coverPage(coverSlide, page) { categoryTitle.open },
                            horizontalArrangement = Arrangement.spacedBy(if (listColumns > 1 && displayMode == LibraryDisplayMode.List) 28.dp else TsuzukiLayout.gridColumnGap),
                            verticalItemSpacing = if (displayMode == LibraryDisplayMode.List) 0.dp else TsuzukiLayout.gridRowGap + air,
                            contentPadding = topRoom.under(PaddingValues(
                                start = gridEdge,
                                end = gridEdge,
                                top = chromeHeight + LibraryTopGap,
                                // While the bottom search field is up, the last row must clear the
                                // dock row (the same band `clearance` already reserves) and the
                                // keyboard that has risen under it.
                                bottom = clearance + TsuzukiTheme.spacing.section +
                                    if (searchQuery != null) {
                                        WindowInsets.ime.asPaddingValues().calculateBottomPadding()
                                    } else {
                                        0.dp
                                    },
                            )),
                        ) {
                            if (!state.searchQuery.isNullOrEmpty() && !state.isLoading) {
                                item(key = "library-search-count", span = StaggeredGridItemSpan.FullLine) {
                                    val scopeCount = state.groupedFavorites.values.sumOf { it.size }
                                    TsuzukiText(
                                        pluralStringResource(MR.plurals.tsuzuki_num_titles, scopeCount, scopeCount),
                                        Modifier.padding(start = 4.dp),
                                        TsuzukiTheme.typography.footnote,
                                        colors.secondary,
                                    )
                                }
                            }
                            if (items.isEmpty()) {
                                item(key = "library-no-results", span = StaggeredGridItemSpan.FullLine) {
                                    Box(
                                        Modifier.fillMaxWidth().heightIn(min = 420.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters) {
                                            InCategoryEmptyState()
                                        } else {
                                            LibrarySearchEmptyState(state.searchQuery, inGrid = true)
                                        }
                                    }
                                }
                            } else {
                                libraryGrid(items, state, badges, category, screenModel, displayMode, progressRing, onOpen, onResume)
                            }
                        }
                    }
                }
            }
        }

        PullPage(
            top = chromeHeight - 8.dp,
            enabled = !state.selectionMode && !categoryTitle.open,
            list = settledGridState.takeUnless { state.isLoading || state.isLibraryEmpty },
            atTop = { !shownGrid.canScrollBackward },
            onRefresh = onRefresh,
            onOpen = onOpen,
        ) {
            when {
                state.isLoading -> LibrarySkeleton(chromeTopForContent, glass, columns, displayMode == LibraryDisplayMode.List)
                else -> androidx.compose.runtime.CompositionLocalProvider(
                    dev.errnolink.tsuzuki.ui.shell.LocalCoverGround provides coverGround,
                    dev.errnolink.tsuzuki.ui.next.LocalTileGround provides ground,
                ) { loadedLibraryBody() }
            }
        }

        SelectionBar(selection, glass, Modifier.align(Alignment.BottomCenter), onHeight = { barHeight = it })
        androidx.compose.runtime.CompositionLocalProvider(LocalShellBottomPadding provides if (selection != null) clearance else LocalShellBottomPadding.current) {
            ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).statusToastPadding())
        }
    }
}

/** This much of the screen a page still covers, or already does, when the header begins to change for it. */
private const val HeaderHandover = 0.15f

private val LibraryTopGap = 2.dp

@Composable
private fun LibraryMessage(
    top: androidx.compose.ui.unit.Dp,
    glass: dev.errnolink.tsuzuki.designsystem.GlassContext? = null,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .then(if (glass != null) Modifier.glassSource(glass) else Modifier)
            .padding(top = top + 8.dp, start = TsuzukiTheme.spacing.gutter, end = TsuzukiTheme.spacing.gutter),
    ) { content() }
}

@Composable
private fun LibrarySkeleton(
    top: androidx.compose.ui.unit.Dp,
    glass: dev.errnolink.tsuzuki.designsystem.GlassContext? = null,
    columns: StaggeredGridCells,
    rows: Boolean = false,
) {
    dev.errnolink.tsuzuki.designsystem.SkeletonClock {
        LazyVerticalStaggeredGrid(
            flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
            columns = columns,
            modifier = Modifier.fillMaxSize().then(if (glass != null) Modifier.glassSource(glass) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(TsuzukiLayout.gridColumnGap),
            verticalItemSpacing = if (rows) 0.dp else TsuzukiLayout.gridRowGap,
            contentPadding = PaddingValues(
                start = if (rows) TsuzukiTheme.spacing.gutter else TsuzukiLayout.gridEdge,
                end = if (rows) TsuzukiTheme.spacing.gutter else TsuzukiLayout.gridEdge,
                top = top + LibraryTopGap,
            ),
        ) {
            items(12, key = { "library-skeleton-$it" }, contentType = { "skeleton" }) {
                if (rows) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dev.errnolink.tsuzuki.designsystem.Skeleton(
                            Modifier.width(48.dp).aspectRatio(2f / 3f),
                            shape = coverShape(),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            dev.errnolink.tsuzuki.designsystem.Skeleton(Modifier.fillMaxWidth(0.7f).height(12.dp), shape = RoundedCornerShape(6.dp))
                            dev.errnolink.tsuzuki.designsystem.Skeleton(Modifier.fillMaxWidth(0.45f).height(12.dp), shape = RoundedCornerShape(6.dp))
                        }
                    }
                } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    dev.errnolink.tsuzuki.designsystem.Skeleton(
                        Modifier.fillMaxWidth()
                            .aspectRatio(2f / 3f),
                        shape = coverShape(),
                    )
                    dev.errnolink.tsuzuki.designsystem.Skeleton(
                        Modifier.fillMaxWidth(0.7f)
                            .height(12.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    dev.errnolink.tsuzuki.designsystem.Skeleton(
                        Modifier.fillMaxWidth(0.45f)
                            .height(12.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                }
                }
            }
        }
    }
}


private fun LazyStaggeredGridScope.libraryGrid(
    libraryItems: List<LibraryItem>,
    state: LibraryScreenModel.State,
    badges: LibraryTileBadges,
    category: Category?,
    screenModel: LibraryScreenModel,
    displayMode: LibraryDisplayMode,
    progressRing: Boolean,
    onOpen: (Long) -> Unit,
    onResume: (Long, Long) -> Unit,
) {
    itemsIndexed(
        libraryItems,
        key = { _, item -> item.id },
        // One content type for every tile mode, so switching Compact/Grid/Wide/Cover keeps each
        // tile's composition and loaded cover instead of rebuilding every cell blank (MOT-06).
        contentType = { _, _ -> if (displayMode == LibraryDisplayMode.List) "row" else "tile" },
    ) { index, item ->
        val motion = TsuzukiTheme.motion
        Box(
            Modifier.animateItem(
                fadeInSpec = null,
                placementSpec = if (motion.reduced) null else KasaneSprings.tab(),
                fadeOutSpec = null,
            ),
        ) {
            LibraryGridItem(
                item = item,
                target = state.continueTargets[item.id],
                badges = badges,
                selected = item.id in state.selection,
                selectionMode = state.selectionMode,
                category = category,
                screenModel = screenModel,
                displayMode = displayMode,
                progressRing = progressRing,
                onOpen = onOpen,
                onResume = onResume,
                isLast = index == libraryItems.lastIndex,
            )
        }
    }
}

@Composable
private fun LibraryGridItem(
    item: LibraryItem,
    target: LibraryScreenModel.ContinueTarget?,
    badges: LibraryTileBadges,
    selected: Boolean,
    selectionMode: Boolean,
    category: Category?,
    screenModel: LibraryScreenModel,
    displayMode: LibraryDisplayMode,
    progressRing: Boolean,
    onOpen: (Long) -> Unit,
    onResume: (Long, Long) -> Unit,
    isLast: Boolean,
    listShowsTiles: Boolean = false,
) {
    val manga = item.libraryManga
    val colors = TsuzukiTheme.colors
    val mergedLabel = stringResource(MR.strings.tsuzuki_merged)
    val overlays = remember(item, target, mergedLabel) { LibraryTileOverlays.from(item, target, mergedLabel) }
    val resume: (() -> Unit)? = target?.let { { onResume(manga.id, it.chapterId) } }
    val currentManga by androidx.compose.runtime.rememberUpdatedState(manga)
    val currentCategory by androidx.compose.runtime.rememberUpdatedState(category)
    val selectLabel = stringResource(MR.strings.tsuzuki_select)
    val markReadLabel = stringResource(MR.strings.action_mark_as_read)
    val markUnreadLabel = stringResource(MR.strings.action_mark_as_unread)
    val changeCategoriesLabel = stringResource(MR.strings.action_move_category)
    val removeFromLibraryLabel = stringResource(MR.strings.remove_from_library)
    val selectOnly: () -> Unit = remember(item.id) {
        {
            screenModel.clearSelection()
            currentCategory?.let { screenModel.toggleSelection(it, currentManga) }
        }
    }
    val menuActions = remember(item.id, selectLabel, markReadLabel, markUnreadLabel, changeCategoriesLabel, removeFromLibraryLabel) {
        listOf(
            ContextMenuAction(selectLabel, icon = { Icon(MenuSymbols.Check, null, tint = TsuzukiTheme.colors.text) }) { currentCategory?.let { screenModel.toggleRangeSelection(it, currentManga) } },
            ContextMenuAction(markReadLabel, icon = { Icon(MaterialSymbols.MenuBook, null, tint = TsuzukiTheme.colors.text) }) { selectOnly(); screenModel.markReadSelection(true) },
            ContextMenuAction(markUnreadLabel, icon = { Icon(MenuSymbols.EyeOff, null, tint = TsuzukiTheme.colors.text) }) { selectOnly(); screenModel.markReadSelection(false) },
            ContextMenuAction(changeCategoriesLabel, icon = { Icon(MenuSymbols.Label, null, tint = TsuzukiTheme.colors.text) }, group = 1) { selectOnly(); screenModel.openChangeCategoryDialog() },
            ContextMenuAction(removeFromLibraryLabel, icon = { Icon(MenuSymbols.Delete, null, tint = TsuzukiTheme.colors.destructive) }, group = 2, destructive = true) { selectOnly(); screenModel.openDeleteMangaDialog() },
        )
    }
    ContextMenu(
        manga.manga.title,
        menuActions,
        onClick = {
            if (selectionMode && category != null) {
                screenModel.toggleSelection(category, manga)
            } else {
                dev.errnolink.tsuzuki.ui.details.DetailsEarlyState.prime(manga.manga)
                onOpen(manga.id)
            }
        },
    ) {
        val effectiveMode = if (listShowsTiles && displayMode == LibraryDisplayMode.List) {
            LibraryDisplayMode.CompactGrid
        } else {
            displayMode
        }
        when (effectiveMode) {
            LibraryDisplayMode.List -> {
                LibraryListRowCurrent(manga, overlays, badges, selected, selectionMode, showSeparator = !isLast, resume)
            }
            else -> dev.errnolink.tsuzuki.ui.next.NextLibraryTile(
                manga = manga.manga,
                // The title's own count: the overlay's is 0 while the unread badge is off.
                progress = dev.errnolink.tsuzuki.ui.next.NextTileProgress.of(manga.readCount, manga.totalChapters, manga.unreadCount, dev.errnolink.tsuzuki.ui.next.nextTileWords()),
                overlays = overlays,
                badges = badges,
                selected = selected,
                onResume = resume,
                showText = effectiveMode != LibraryDisplayMode.CoverOnlyGrid,
                progressRing = progressRing,
                selectionMode = selectionMode,
            )
        }
    }
}

/** What the Library does with the chosen titles. A null action is not offered for them. */
@Composable
internal fun librarySelectionView(
    state: LibraryScreenModel.State,
    onChangeCategoryClicked: () -> Unit,
    onMarkAsReadClicked: () -> Unit,
    onMarkAsUnreadClicked: () -> Unit,
    onDownloadClicked: ((eu.kanade.presentation.manga.DownloadAction) -> Unit)?,
    onDeleteClicked: () -> Unit,
    onMigrateClicked: () -> Unit,
    onMergeClicked: () -> Unit,
    onSelectionUpdateClicked: () -> Unit,
    onClickCollectRecommendations: (() -> Unit)?,
    onClickAddToMangaDex: (() -> Unit)?,
    onClickResetInfo: (() -> Unit)?,
    onClickCleanTitles: (() -> Unit)?,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onEnd: () -> Unit,
): SelectionView? {
    if (!state.selectionMode) return null
    // Of a title in several categories one entry is enough.
    val allRead = remember(state.selection, state.libraryData) {
        state.libraryData.favorites.filter { it.libraryManga.id in state.selection }.let { chosen -> chosen.isNotEmpty() && chosen.all { it.libraryManga.unreadCount <= 0L } }
    }
    val read = SelectionAction(stringResource(if (allRead) MR.strings.action_mark_as_read else MR.strings.tsuzuki_mark_read), MaterialSymbols.MenuBook, onClick = onMarkAsReadClicked)
    val unread = SelectionAction(stringResource(if (allRead) MR.strings.tsuzuki_mark_unread else MR.strings.action_mark_as_unread), MenuSymbols.EyeOff, onClick = onMarkAsUnreadClicked)
    val update = SelectionAction(stringResource(MR.strings.tsuzuki_update_selected), TsuzukiIcons.RefreshCw, onClick = onSelectionUpdateClicked)
    val download = onDownloadClicked?.let { start ->
        SelectionAction(
            stringResource(MR.strings.action_download),
            TsuzukiIcons.Download,
            choices = eu.kanade.presentation.manga.DownloadAction.entries.map { choice -> PullDownAction(downloadActionLabel(choice)) { start(choice) } },
        )
    }
    return SelectionView(
        count = state.selection.size,
        main = if (allRead) unread else read,
        beside = listOf(SelectionAction(stringResource(MR.strings.action_move_category), MenuSymbols.Label, onClick = onChangeCategoryClicked), download ?: update),
        more = buildList {
            add(if (allRead) read else unread)
            if (download != null) add(update)
            add(SelectionAction(stringResource(MR.strings.action_migrate), MenuSymbols.Migrate, onClick = onMigrateClicked))
            add(SelectionAction(stringResource(MR.strings.tsuzuki_merge), TsuzukiIcons.Link, onClick = onMergeClicked))
            onClickCollectRecommendations?.let { add(SelectionAction(stringResource(MR.strings.tsuzuki_collect_recommendations), MenuSymbols.Recommend, onClick = it)) }
            onClickAddToMangaDex?.let { add(SelectionAction(stringResource(MR.strings.tsuzuki_add_to_mangadex), MenuSymbols.Globe, onClick = it)) }
            onClickResetInfo?.let { add(SelectionAction(stringResource(MR.strings.tsuzuki_reset_information), TsuzukiIcons.RotateCcw, onClick = it)) }
            // SY -->
            onClickCleanTitles?.let { add(SelectionAction(stringResource(SYMR.strings.action_clean_titles), MenuSymbols.Clear, onClick = it)) }
            // SY <--
            add(SelectionAction(stringResource(MR.strings.remove_from_library), MenuSymbols.Delete, removes = true, onClick = onDeleteClicked))
        },
        onSelectAll = onSelectAll,
        onInvert = onInvert,
        onEnd = onEnd,
    )
}

@Composable
private fun downloadActionLabel(choice: eu.kanade.presentation.manga.DownloadAction): String = when (choice) {
    eu.kanade.presentation.manga.DownloadAction.NEXT_1_CHAPTER -> pluralStringResource(MR.plurals.download_amount, 1, 1)
    eu.kanade.presentation.manga.DownloadAction.NEXT_5_CHAPTERS -> pluralStringResource(MR.plurals.download_amount, 5, 5)
    eu.kanade.presentation.manga.DownloadAction.NEXT_10_CHAPTERS -> pluralStringResource(MR.plurals.download_amount, 10, 10)
    eu.kanade.presentation.manga.DownloadAction.NEXT_25_CHAPTERS -> pluralStringResource(MR.plurals.download_amount, 25, 25)
    eu.kanade.presentation.manga.DownloadAction.UNREAD_CHAPTERS -> stringResource(MR.strings.download_unread)
    eu.kanade.presentation.manga.DownloadAction.BOOKMARKED_CHAPTERS -> stringResource(MR.strings.download_bookmarked)
}
