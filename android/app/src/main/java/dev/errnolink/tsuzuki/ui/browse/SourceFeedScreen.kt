package dev.errnolink.tsuzuki.ui.browse

import dev.errnolink.tsuzuki.ui.shell.librarySelection
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Banner
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.ListFilter
import dev.errnolink.tsuzuki.designsystem.NoticeTone
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.rememberTopBarSearch
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.ui.shell.ShellActionSheet
import dev.errnolink.tsuzuki.ui.shell.ShellContentScaffold
import dev.errnolink.tsuzuki.ui.shell.FeedSectionSkeleton
import dev.errnolink.tsuzuki.ui.shell.ShellSheetAction
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.browse.SourceFeedUI
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteScreenModel
import kotlinx.collections.immutable.ImmutableList
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus


@Composable
fun SourceFeedScreen(
    name: String,
    isLoading: Boolean,
    items: ImmutableList<SourceFeedUI>,
    hasFilters: Boolean,
    onFabClick: () -> Unit,
    onClickBrowse: () -> Unit,
    onClickLatest: () -> Unit,
    onClickSavedSearch: (SavedSearch) -> Unit,
    // KMK -->
    // onClickDelete: (FeedSavedSearch) -> Unit,
    onLongClickFeed: (SourceFeedUI.SourceSavedSearch) -> Unit,
    // KMK <--
    onClickManga: (Manga) -> Unit,
    onClickSearch: (String) -> Unit,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    getMangaState: @Composable (Manga) -> State<Manga>,
    // KMK -->
    navigateUp: () -> Unit,
    onWebViewClick: (() -> Unit)?,
    onToggleIncognito: () -> Unit,
    onSourceSettingClick: (() -> Unit?)?,
    onSortFeedClick: (() -> Unit)?,
    onLongClickManga: (Manga) -> Unit,
    bulkFavoriteScreenModel: BulkFavoriteScreenModel,
    // KMK <--
) {
    // KMK -->
    val bulkFavoriteState by bulkFavoriteScreenModel.state.collectAsState()
    // KMK <--

    var showActions by remember { mutableStateOf(false) }
    ShellActionSheet(
        visible = showActions,
        title = name,
        actions = buildList {
            add(ShellSheetAction("Select manga", onClick = bulkFavoriteScreenModel::toggleSelectionMode))
            onWebViewClick?.let { add(ShellSheetAction("Open website", onClick = it)) }
            add(ShellSheetAction("Toggle incognito", onClick = onToggleIncognito))
            onSortFeedClick?.let { add(ShellSheetAction("Sort feed", onClick = it)) }
            onSourceSettingClick?.let { add(ShellSheetAction("Source settings") { it() }) }
        },
        onDismissRequest = { showActions = false },
    )
    val search = rememberTopBarSearch(
            query = searchQuery.orEmpty(),
            onQueryChange = onSearchQueryChange,
            placeholder = "Search $name",
            onSearch = { onClickSearch(searchQuery.orEmpty()) },
            onClose = { onSearchQueryChange(null) },
        )
    LaunchedEffect(bulkFavoriteState.selectionMode) {
        if (bulkFavoriteState.selectionMode) {
            search.state.collapse()
        } else {
            search.state.expand()
        }
    }
    ShellContentScaffold(
        title = name,
        navigateUp = navigateUp,
        selection = if (!bulkFavoriteState.selectionMode) null else librarySelection(
            count = bulkFavoriteState.selection.size,
            running = bulkFavoriteState.isRunning,
            onAdd = bulkFavoriteScreenModel::addFavorite,
            onSelectAll = { items.flatMap { it.results.orEmpty() }.forEach(bulkFavoriteScreenModel::select) },
            onInvert = { bulkFavoriteScreenModel.reverseSelection(items.flatMap { it.results.orEmpty() }) },
            onEnd = { bulkFavoriteScreenModel.toggleSelectionMode(false) },
        ),
        actions =
            listOf(
                ShellTopAction("Filters and saved searches", TsuzukiIcons.ListFilter, onFabClick, active = hasFilters),
                ShellTopAction("More", TsuzukiIcons.Ellipsis, { showActions = true }),
            ),
        search = search,
        // Rows of covers run to the edge of the window; cut at a reading column they look broken off.
        capContent = false,
    ) { paddingValues ->
        if (isLoading) {
            dev.errnolink.tsuzuki.designsystem.SkeletonClock {
                androidx.compose.foundation.layout.Column(Modifier.padding(paddingValues + topSmallPaddingValues)) {
                    FeedSectionSkeleton()
                    FeedSectionSkeleton()
                }
            }
        }
        else SourceFeedList(
            items = items,
            paddingValues = paddingValues,
            getMangaState = getMangaState,
            onClickBrowse = onClickBrowse,
            onClickLatest = onClickLatest,
            onClickSavedSearch = onClickSavedSearch,
            onLongClickFeed = onLongClickFeed,
            onClickManga = onClickManga,
            onLongClickManga = onLongClickManga,
            selection = bulkFavoriteState.selection,
            selecting = bulkFavoriteState.selectionMode,
        )
    }
}

@Composable
fun SourceFeedList(
    items: ImmutableList<SourceFeedUI>,
    paddingValues: PaddingValues,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickBrowse: () -> Unit,
    onClickLatest: () -> Unit,
    onClickSavedSearch: (SavedSearch) -> Unit,
    // KMK -->
    // onClickDelete: (FeedSavedSearch) -> Unit,
    onLongClickFeed: (SourceFeedUI.SourceSavedSearch) -> Unit,
    // KMK <--
    onClickManga: (Manga) -> Unit,
    // KMK -->
    onLongClickManga: (Manga) -> Unit,
    selection: List<Manga>,
    selecting: Boolean,
    // KMK <--
) {
    LazyColumn(
        flingBehavior = tsuzukiFlingBehavior(),
        contentPadding = paddingValues + topSmallPaddingValues,
    ) {
        // KMK -->
        items(
            items,
            key = { "source-feed-${it.id}" },
        ) { item ->
            // KMK <--
            GlobalSearchResultItem(
                title =
                // KMK -->
                if (item !is SourceFeedUI.SourceSavedSearch) {
                    stringResource(item.title as StringResource)
                } else {
                    // KMK <--
                    item.title
                },
                subtitle = null,
                onLongClick = if (item is SourceFeedUI.SourceSavedSearch) {
                    {
                        // KMK -->
                        onLongClickFeed(item)
                        // KMK <--
                    }
                } else {
                    null
                },
                onClick = when (item) {
                    is SourceFeedUI.Browse -> onClickBrowse
                    is SourceFeedUI.Latest -> onClickLatest
                    is SourceFeedUI.SourceSavedSearch -> {
                        { onClickSavedSearch(item.savedSearch) }
                    }
                },
            ) {
                SourceFeedItem(
                    item = item,
                    getMangaState = { getMangaState(it) },
                    onClickManga = onClickManga,
                    // KMK -->
                    onLongClickManga = onLongClickManga,
                    selection = selection,
                    selecting = selecting,
                    // KMK <--
                )
            }
        }
    }
}

@Composable
fun SourceFeedItem(
    item: SourceFeedUI,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickManga: (Manga) -> Unit,
    // KMK -->
    onLongClickManga: (Manga) -> Unit,
    selection: List<Manga>,
    selecting: Boolean,
    // KMK <--
) {
    val results = item.results
    when {
        results == null -> {
            GlobalSearchLoadingResultItem()
        }
        results.isEmpty() -> {
            Banner(
                message = stringResource(MR.strings.no_results_found),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                tone = NoticeTone.Neutral,
            )
        }
        else -> {
            GlobalSearchCardRow(
                titles = item.results.orEmpty(),
                getManga = getMangaState,
                onClick = onClickManga,
                // KMK -->
                onLongClick = onLongClickManga,
                selection = selection,
                    selecting = selecting,
                // KMK <--
            )
        }
    }
}

