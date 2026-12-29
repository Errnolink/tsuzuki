package dev.errnolink.tsuzuki.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import dev.errnolink.tsuzuki.designsystem.*
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.library.LocalShellTabScrollStates
import dev.errnolink.tsuzuki.ui.library.ShellTabScrollStates
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import dev.errnolink.tsuzuki.ui.shell.LocalShellArrivals
import dev.errnolink.tsuzuki.ui.shell.LocalShellBottomPadding
import dev.errnolink.tsuzuki.ui.shell.LocalShellGlass
import dev.errnolink.tsuzuki.ui.shell.ShellSearch
import dev.errnolink.tsuzuki.ui.shell.TsuzukiTab
import dev.errnolink.tsuzuki.ui.shell.TsuzukiTabBar
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.feed.FeedTab
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.home.navigationTabs
import eu.kanade.tachiyomi.ui.home.openTabBottomTab
import eu.kanade.tachiyomi.ui.home.openTabFeedSegment
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import dev.errnolink.tsuzuki.preference.BarHiding
import kotlin.math.roundToInt

@Composable
internal fun HomeShell(
    tabNavigator: TabNavigator,
    navigator: Navigator,
    librarySearchEvents: Channel<String>,
    openTabEvents: Channel<HomeScreen.Tab>,
    showBottomNavEvents: Channel<Boolean>,
    reselect: kotlinx.coroutines.flow.MutableSharedFlow<String>,
) {
    val scope = rememberCoroutineScope()
    val glass = rememberGlassContext(enableTabLens = true)
    val seedFlow = remember {
        if (MergeUseSwitch.enabled) {
            Injekt.get<DatabaseHandler>().subscribeToOneOrNull { merge_libraryQueries.recentLibraryMangaId() }
        } else {
            Injekt.get<GetHistory>().subscribeRecent(1).map { it.firstOrNull()?.mangaId }
        }
    }
    val seedMangaId by seedFlow.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(seedMangaId) { seedMangaId?.let(MangaHero::requestCardColor) }
    val themeColors = TsuzukiTheme.colors
    val arrivals = rememberCoverArrivalState()
    val density = LocalDensity.current
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val navigationStyle by uiPreferences.navigationStyle().collectAsState()
    val bottomBarLabels by uiPreferences.bottomBarLabels().collectAsState()
    val visibleTabs = visibleNavigationTabs(navigationTabs(navigationStyle)) { it.isEnabled() }
    // NAV-05: the tab pill lives at the shell level, so a bar that remounts (bottom-bar hide/
    // show, a change of its place) keeps its pill instead of re-seeding one mid-flight.
    val tabPill = remember { TsuzukiPillMotion(scope, 0) }
    val searchQuery by ShellSearch.query.collectAsState()
    val initialBottomHeight = with(density) { ShellBottomBarChrome.Clearance.roundToPx() }
    var bottomHeight by remember { mutableIntStateOf(initialBottomHeight) }
    // The tab that asked for the bar's place, for its picked titles. The others keep their bar: at the top one can still go to them.
    val barTakenBy by produceState<String?>(null) {
        showBottomNavEvents.receiveAsFlow().collectLatest { show -> value = if (show) null else tabNavigator.current.key }
    }
    val bottomVisible = barTakenBy != tabNavigator.current.key
    val scrollStates = androidx.compose.runtime.saveable.rememberSaveable(saver = ShellTabScrollStates.Saver) { ShellTabScrollStates() }
    val atTop = rememberNavigationPlace() == NavigationPlace.TopCentre
    val shellBottomPadding = when {
        atTop -> 0.dp
        bottomVisible -> with(density) { bottomHeight.toDp() }
        else -> 0.dp
    }
    val status = LocalStatusLayer.current
    val topRoom = remember(status) { TopRoom { status?.room() ?: 0.dp } }
    // Before the tabs: the handler that registers last wins, so a tab's own Back comes first, also after a return from another screen.
    BackHandler(enabled = tabNavigator.current != LibraryTab && searchQuery == null) { tabNavigator.current = LibraryTab }
    CompositionLocalProvider(
        LocalNavigator provides navigator,
        LocalShellGlass provides glass,
        dev.errnolink.tsuzuki.designsystem.LocalGlassContext provides glass,
        LocalShellArrivals provides arrivals,
        LocalShellBottomPadding provides shellBottomPadding,
        LocalShellTabScrollStates provides scrollStates,
        LocalTopRoom provides topRoom,
    ) {
        Box(Modifier.fillMaxSize()) {
            val reducedMotion = TsuzukiTheme.motion.reduced
            // WP3.2: the body's tab-switch fade-through has a background under it, so the frame
            // where both tab contents are half-faded never dips to the window behind the app.
            Box(Modifier.fillMaxSize().background(themeColors.background)) {
            val tabSwitch = updateTransition(tabNavigator.current, label = "tab-switch")
            // One clock for the whole switch (WP3.2): this morph starts the same frame as the
            // body transition and lasts its full duration; the top row's header swap reads it.
            val tabMorph = remember { Animatable(1f) }
            LaunchedEffect(tabNavigator.current.key) {
                if (reducedMotion) {
                    tabMorph.snapTo(1f)
                } else {
                    if (tabMorph.value >= 0.999f || tabMorph.value <= 0.001f) tabMorph.snapTo(0f)
                    tabMorph.animateTo(1f, tween(M3Motion.Calm.TabChange, easing = M3Motion.Emphasized))
                }
            }
            SideEffect { ShellTopControls.publishTabMorph(tabMorph::value) }
            CompositionLocalProvider(
                LocalNavigationMotion provides
                    (tabSwitch.currentState != tabSwitch.targetState || tabSwitch.isRunning),
            ) {
            CompositionLocalProvider(dev.errnolink.tsuzuki.designsystem.LocalTsuzukiColors provides themeColors) {
                tabSwitch.AnimatedContent(
                    modifier = Modifier.fillMaxSize()
                        .clearOfSides(),
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(M3Motion.reducedFade()) togetherWith fadeOut(M3Motion.reducedFade())
                        } else {
                            val outMillis = (M3Motion.Calm.TabChange * M3Motion.FadeThroughThreshold).toInt()
                            val inMillis = M3Motion.Calm.TabChange - outMillis
                            val appear: FiniteAnimationSpec<Float> =
                                tween(inMillis, delayMillis = outMillis, easing = M3Motion.EmphasizedDecelerate)
                            fadeIn(appear) +
                                scaleIn(appear, initialScale = M3Motion.FadeThroughScale) togetherWith
                                fadeOut(tween(outMillis, easing = M3Motion.EmphasizedAccelerate))
                        }
                    },
                ) { tab ->
                    CompositionLocalProvider(
                        dev.errnolink.tsuzuki.ui.shell.LocalShellTopActive provides (tab == tabSwitch.targetState),
                    ) {
                        tabNavigator.saveableState(key = "currentTab", tab) {
                            tab.Content()
                        }
                    }
                }
            }
            }
            }
            // At the top the bar takes no room from the actions for picked titles, so it stays.
            val aside = remember { Animatable(if (bottomVisible) 0f else 1f) }
            LaunchedEffect(bottomVisible, reducedMotion) {
                // It leaves for the actions of picked titles as they come, and returns as they go.
                aside.animateTo(if (bottomVisible) 0f else 1f, if (reducedMotion) M3Motion.reducedFade() else KasaneSprings.nav(false))
            }
            val barStands by remember { derivedStateOf { aside.value < 1f } }
            if (bottomVisible || barStands || atTop) {
                val haptics by rememberUpdatedState(TsuzukiTheme.haptics)
                val categoryRise = remember {
                    CategoryRise(
                        onPick = { page ->
                            LibraryPages.wanted.value = page.id
                            tabNavigator.current = LibraryTab
                        },
                        haptic = { raised -> if (raised) haptics.lift() else haptics.select() },
                    )
                }
                val categoriesName = stringResource(MR.strings.categories)
                val categoryMenu = remember(categoriesName) {
                    TabMenu(categoriesName) {
                        val inFront = tabNavigator.current == LibraryTab
                        LibraryPages.order.mapIndexed { index, page ->
                            ContextMenuAction(page.name, selected = if (inFront) index == 0 else null) {
                                LibraryPages.wanted.value = page.id
                                tabNavigator.current = LibraryTab
                            }
                        }
                    }
                }
                val shellOwner = LocalShellTopOwner.current
                val tabItems = visibleTabs.map { tab ->
                    val badgeCount = key(tab.key) { rememberTabBadgeCount(tab) }
                    TsuzukiTab(
                        key = tab.key,
                        title = tab.options.title,
                        icon = { dev.errnolink.tsuzuki.ui.shell.ShellTabIcon(tab, badgeCount = badgeCount) },
                        onClick = {
                            // Going to another tab closes an open search first.
                            if (atTop) shellOwner?.let { ShellTopControls.declarations[it]?.search }?.takeIf { it.state.expanded }?.let(ShellTopControls::closeSearch)
                            if (tabNavigator.current.key == tab.key) {
                                reselect.tryEmit(tab.key)
                                if (tab == MoreTab) scope.launch { tab.onReselect(navigator) }
                            } else {
                                tabNavigator.current = tab
                            }
                        },
                        badge = badgeCount > 0,
                        hold = categoryRise.takeIf { !atTop && tab == LibraryTab },
                        menu = categoryMenu.takeIf { atTop && tab == LibraryTab },
                    )
                }
                val selectedIndex = visibleTabs.indexOfFirst { it.key == tabNavigator.current.key }.coerceAtLeast(0)
                // NAV-02: the bar reads THIS shell's own declaration (the current tab
                // root's search), never the global front — a pushed page no longer strips the
                // trailing search circle while the pop is still flying.
                val activeSearch = shellOwner?.let { ShellTopControls.declarations[it]?.search }
                // N15: derived from scroll state — never collapsed while a search is open, so
                // closing the search returns the complete bar, labels first.
                val barFolded = shellTabBarCollapsed(glass.navigationMinimized, glass.searchActive)
                val fold = rememberBarFold(glass, barFolded)
                if (atTop) {
                    val navigation = TopNavigation(tabItems, selectedIndex, bottomBarLabels, activeSearch, glass, tabPill, barFolded, fold)
                    SideEffect { ShellTopControls.navigation = navigation }
                    DisposableEffect(Unit) { onDispose { ShellTopControls.navigation = null } }
                } else {
                val slides = fold.hiding == BarHiding.SLIDE
                CategoryRiseLayer(categoryRise, with(density) { bottomHeight.toDp() })
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .onSizeChanged { size -> bottomHeight = size.height }
                        // The box ends at the screen's own edge, so its height takes all of it out.
                        .offset {
                            val away = if (reducedMotion) 0f else aside.value.coerceAtLeast(0f)
                            IntOffset(0, (bottomHeight * maxOf(away, if (slides) fold.progress() else 0f)).roundToInt())
                        }
                        .then(if (reducedMotion) Modifier.graphicsLayer { alpha = 1f - aside.value.coerceIn(0f, 1f) } else Modifier)
                        .then(if (bottomVisible) Modifier else Modifier.inert())
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(
                            horizontal = ShellBottomBarChrome.HorizontalPadding,
                            vertical = ShellBottomBarChrome.VerticalPadding,
                        )
                        .widthIn(max = ShellBottomBarChrome.MaxWidth),
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        TsuzukiTabBar(
                            modifier = Modifier.fillMaxWidth(),
                            tabs = tabItems,
                            selectedIndex = selectedIndex,
                            isInline = barFolded && !slides,
                            progress = if (slides) StandingBar else fold.progress,
                            onExpand = { glass.expandNavigation() },
                            showLabels = bottomBarLabels,
                            search = activeSearch,
                            glass = glass,
                            pill = tabPill,
                        )
                    }
                }
                }
            }
        }
    }
    LaunchedEffect(tabNavigator.current.key, navigator.lastItem) {
        // Also when the bar only leans: the next page starts its own distance.
        glass.expandNavigation()
    }
    // Leaving Library/Browse (or opening another screen on top) closes the dock search.
    LaunchedEffect(Unit) {
        dev.errnolink.tsuzuki.ui.shell.TabToolRequests.openDownloadQueue.collect {
            navigator.push(DownloadQueueScreen)
        }
    }
    LaunchedEffect(visibleTabs) {
        if (tabNavigator.current !in visibleTabs) tabNavigator.current = LibraryTab
    }
    LaunchedEffect(Unit) {
        launch {
            librarySearchEvents.receiveAsFlow().collectLatest {
                tabNavigator.current = LibraryTab
                LibraryTab.search(it)
            }
        }
        launch {
            openTabEvents.receiveAsFlow().collectLatest {
                openTabFeedSegment(it, navigationStyle)?.let(FeedTab::openSegment)
                openTabBottomTab(it, navigationStyle)?.let { tab -> tabNavigator.current = tab }
                if (it is HomeScreen.Tab.Library && it.mangaIdToOpen != null) {
                    // Of two links right after each other the first one's title is already on its way.
                    navigator.popUntilRoot()
                    navigator.push(MangaScreen(it.mangaIdToOpen))
                }
                if (it is HomeScreen.Tab.More) {
                    if (it.toDownloads) navigator.push(DownloadQueueScreen)
                    else if (it.toLibraryUpdateErrors) navigator.push(LibraryUpdateErrorScreen())
                }
            }
        }
    }
}

/** A bar that slides away keeps its shape. */
private val StandingBar = { 0f }

internal inline fun visibleNavigationTabs(
    tabs: List<eu.kanade.presentation.util.Tab>,
    enabled: (eu.kanade.presentation.util.Tab) -> Boolean,
): List<eu.kanade.presentation.util.Tab> = tabs.filter(enabled)

@Composable
private fun rememberTabBadgeCount(tab: eu.kanade.presentation.util.Tab): Int {
    val initialCount = remember(tab.key) {
        when (tab) {
            UpdatesTab -> {
                val preferences = Injekt.get<LibraryPreferences>()
                if (preferences.newShowUpdatesCount().get()) preferences.newUpdatesCount().get() else 0
            }
            BrowseTab -> Injekt.get<SourcePreferences>().extensionUpdatesCount().get()
            else -> 0
        }
    }
    val count by produceState(initialCount, tab.key) {
        when (tab) {
            UpdatesTab -> {
                val preferences = Injekt.get<LibraryPreferences>()
                combine(preferences.newShowUpdatesCount().changes(), preferences.newUpdatesCount().changes()) { show, count -> if (show) count else 0 }
                    .collectLatest { value = it }
            }
            BrowseTab -> Injekt.get<SourcePreferences>().extensionUpdatesCount().changes().collectLatest { value = it }
            else -> Unit
        }
    }
    return count
}
