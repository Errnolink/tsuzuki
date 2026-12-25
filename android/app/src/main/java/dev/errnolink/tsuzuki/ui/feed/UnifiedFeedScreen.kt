package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.PullDownConfirmSheet
import dev.errnolink.tsuzuki.designsystem.ToastAction
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.designsystem.rememberTopBarSearch
import androidx.activity.compose.BackHandler
import eu.kanade.tachiyomi.ui.history.HistoryTab
import dev.errnolink.tsuzuki.ui.motion.openTitle
import dev.errnolink.tsuzuki.ui.shell.LocalPullPanel
import dev.errnolink.tsuzuki.ui.shell.LocalShellGlass
import dev.errnolink.tsuzuki.ui.shell.TabToolRequests
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.feed.FeedTab
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import java.time.LocalDate
import kotlinx.coroutines.flow.collectLatest
import mihon.feature.upcoming.UpcomingScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

class UnifiedFeedScreen : Screen() {

    override val key: ScreenKey = "UnifiedFeedScreen"

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val screenModel = rememberScreenModel { UnifiedFeedScreenModel() }
        val state by screenModel.state.collectAsState()
        // The status chip tells how a library update goes.

        var activeTab by rememberSaveable { mutableStateOf(FeedHostTab.FEED) }
        val pendingSegment = FeedTab.pendingSegment
        LaunchedEffect(pendingSegment) {
            if (pendingSegment >= 0) {
                activeTab = if (pendingSegment == FeedTab.SEGMENT_HISTORY) FeedHostTab.HISTORY else FeedHostTab.FEED
                FeedTab.pendingSegment = -1
            }
        }

        if (activeTab == FeedHostTab.HISTORY) {
            BackHandler { activeTab = FeedHostTab.FEED }
            HistoryTab.Content()
            return
        }
        val feedListState = rememberLazyListState()

        LaunchedEffect(Unit) {
            HomeScreen.reselectEvents.collect {
                if (it == FeedTab.key) feedListState.scrollToItem(0)
            }
        }

        val feedToasts = remember { ToastHostState() }
        val markedReadPattern = stringResource(MR.strings.tsuzuki_marked_as_read)
        val undoLabel = stringResource(MR.strings.action_undo)
        LaunchedEffect(screenModel, feedToasts) {
            screenModel.markReadUndo.collect { undo ->
                feedToasts.show(
                    markedReadPattern.format(undo.title),
                    action = ToastAction(undoLabel) { screenModel.undoMarkRead(undo.chapterIds) },
                )
            }
        }
        LaunchedEffect(screenModel, feedToasts) {
            screenModel.markReadFailure.collect {
                feedToasts.show(context.stringResource(MR.strings.tsuzuki_mark_read_failed))
            }
        }

        var confirmMarkReadDay by remember { mutableStateOf<LocalDate?>(null) }
        var confirmMarkReadGroups by remember { mutableStateOf<List<FeedTitleGroup>>(emptyList()) }
        var confirmMarkReadAll by remember { mutableStateOf(false) }

        val feedSearch = rememberTopBarSearch(
            query = state.searchQuery.orEmpty(),
            onQueryChange = screenModel::setQuery,
            placeholder = stringResource(MR.strings.tsuzuki_search_feed),
            onClose = { screenModel.setQuery(null) },
        )
        LaunchedEffect(state.searchQuery) {
            if (state.searchQuery == null) feedSearch.state.collapse() else feedSearch.state.expand()
        }
        LaunchedEffect(Unit) {
            TabToolRequests.markAllFeedRead.collect {
                confirmMarkReadAll = true
            }
        }
        val pull = LocalPullPanel.current
        LaunchedEffect(Unit) {
            screenModel.navigation.collectLatest { nav ->
                when (nav) {
                    is FeedNavigation.Title -> openTitle(navigator, nav.id)
                    is FeedNavigation.Chapter -> {
                        pull?.leave()
                        dev.errnolink.tsuzuki.reader.ReaderTransition.open(
                            context,
                            ReaderActivity.newIntent(context, nav.mangaId, nav.chapterId),
                        )
                    }
                }
            }
        }

        val glass = LocalShellGlass.current ?: rememberGlassContext()

        confirmMarkReadDay?.let { day ->
            val dayTitle = feedDayText(day)
            val markAllReadLabel = stringResource(MR.strings.tsuzuki_mark_all_read)
            PullDownConfirmSheet(
                visible = true,
                title = markAllReadLabel,
                message = stringResource(
                    MR.strings.tsuzuki_mark_all_read_for_day_count,
                    dayTitle,
                    markableUnreadCount(confirmMarkReadGroups),
                ),
                confirmLabel = markAllReadLabel,
                onConfirm = {
                    screenModel.markGroupsAsRead(confirmMarkReadGroups, dayTitle)
                    confirmMarkReadDay = null
                    confirmMarkReadGroups = emptyList()
                },
                onDismissRequest = {
                    confirmMarkReadDay = null
                    confirmMarkReadGroups = emptyList()
                },
            )
        }
        if (confirmMarkReadAll) {
            var count by remember(state.selectedChip, state.searchQuery, state.isMangaDexLoggedIn) { mutableStateOf<Int?>(null) }
            LaunchedEffect(state.selectedChip, state.searchQuery, state.isMangaDexLoggedIn) {
                val actionable = screenModel.markAllCount()
                if (actionable == null) confirmMarkReadAll = false else count = actionable
            }
            count?.let { actionable ->
                val feedLabel = stringResource(MR.strings.tsuzuki_feed)
                val markAllReadLabel = stringResource(MR.strings.tsuzuki_mark_all_read)
                PullDownConfirmSheet(
                    visible = true,
                    title = markAllReadLabel,
                    message = when (actionable) {
                        0 -> stringResource(MR.strings.tsuzuki_feed_empty_unread)
                        1 -> stringResource(MR.strings.tsuzuki_mark_one_unread_confirm)
                        else -> stringResource(MR.strings.tsuzuki_mark_n_unread_confirm, actionable)
                    },
                    confirmLabel = markAllReadLabel,
                    onConfirm = {
                        confirmMarkReadAll = false
                        if (actionable > 0) screenModel.markAllAsRead(feedLabel)
                    },
                    onDismissRequest = { confirmMarkReadAll = false },
                )
            }
        }
        DayFeed(
            state, screenModel, feedListState, feedSearch, glass, feedToasts,
            openTitle = { openTitle(navigator, it) },
            history = { activeTab = FeedHostTab.HISTORY },
            calendar = { navigator.push(UpcomingScreen()) },
            markAll = { confirmMarkReadAll = true },
            markDay = { day, groups -> confirmMarkReadDay = day; confirmMarkReadGroups = groups },
        )
    }
}
