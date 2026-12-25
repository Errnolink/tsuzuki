package eu.kanade.tachiyomi.ui.browse.source.browse

import dev.errnolink.tsuzuki.ui.shell.restsWhile
import dev.errnolink.tsuzuki.ui.shell.librarySelection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.Chip
import dev.errnolink.tsuzuki.designsystem.ProgressRing
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.rememberTopBarSearch
import dev.errnolink.tsuzuki.ui.browse.BrowseSourceContent
import dev.errnolink.tsuzuki.ui.browse.MissingSourceScreen
import dev.errnolink.tsuzuki.ui.category.ChangeCategoryDialog
import dev.errnolink.tsuzuki.ui.settings.ChoiceSheet
import dev.errnolink.tsuzuki.ui.shell.ShellActionSheet
import dev.errnolink.tsuzuki.ui.shell.ShellContentScaffold
import dev.errnolink.tsuzuki.ui.shell.ShellSheetAction
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.presentation.browse.components.BulkFavoriteDialogs
import eu.kanade.presentation.browse.components.RemoveMangaDialog
import eu.kanade.presentation.browse.components.SavedSearchCreateDialog
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.getHomeUrlOrNull
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteScreenModel
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreenModel.Listing
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.toast
import exh.md.follows.MangaDexFollowsScreen
import exh.source.anyIs
import exh.source.getMainSource
import exh.ui.smartsearch.SmartSearchScreen
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import mihon.feature.migration.dialog.MigrateMangaDialog
import mihon.presentation.core.util.collectAsLazyPagingItems
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.LocalSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.source.ExhPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class BrowseSourceScreen(
    val sourceId: Long,
    private val listingQuery: String?,
    // SY -->
    private val filtersJson: String? = null,
    private val savedSearch: Long? = null,
    /** being set when called from [SmartSearchScreen] or when click on a manga from this screen
     * which was previously opened from `SmartSearchScreen` */
    private val smartSearchConfig: SourcesScreen.SmartSearchConfig? = null,
    // SY <--
) : Screen(), AssistContentScreen {

    private var assistUrl: String? = null

    override fun onProvideAssistUrl() = assistUrl

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        if (!ifSourcesLoaded()) {
            ShellContentScaffold(
                title = stringResource(MR.strings.browse),
                navigateUp = navigator::pop,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ProgressRing(0f, stringResource(MR.strings.loading))
                }
            }
            return
        }

        val screenModel = rememberScreenModel {
            BrowseSourceScreenModel(
                sourceId = sourceId,
                listingQuery = listingQuery,
                // SY -->
                filtersJson = filtersJson,
                savedSearch = savedSearch,
                // SY <--
            )
        }
        val state by screenModel.state.collectAsState()

        val navigateUp: () -> Unit = {
            when {
                !state.isUserQuery && state.toolbarQuery != null -> screenModel.setToolbarQuery(null)
                else -> navigator.pop()
            }
        }

        // SY -->
        val context = LocalContext.current
        // SY <--

        // KMK -->
        screenModel.source.let {
            // KMK <--
            if (it is StubSource) {
                MissingSourceScreen(
                    source = it,
                    navigateUp = navigateUp,
                )
                return
            }
        }

        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current
        val uriHandler = LocalUriHandler.current
        val toasts = remember { ToastHostState() }

        val onHelpClick = { uriHandler.openUri(LocalSource.HELP_URL) }
        val onWebViewClick = f@{
            val source = screenModel.source as? HttpSource ?: return@f
            // KMK -->
            // An extension that fails to give its URL would crash the app
            val url = source.getHomeUrlOrNull() ?: return@f
            // KMK <--
            navigator.push(
                WebViewScreen(
                    url = /* KMK --> */ url /* KMK <-- */,
                    initialTitle = source.name,
                    sourceId = source.id,
                ),
            )
        }

        // KMK -->
        val bulkFavoriteScreenModel = rememberScreenModel { BulkFavoriteScreenModel() }
        val bulkFavoriteState by bulkFavoriteScreenModel.state.collectAsState()

        // KMK <--

        LaunchedEffect(screenModel.source) {
            // KMK -->
            assistUrl = (screenModel.source as? HttpSource)?.getHomeUrlOrNull()
            // KMK <--
        }

        // KMK -->
        // Komikku's MangaDex, which the follows need, not the extension's own source kept when building it failed
        val isMangaDex = screenModel.source.getMainSource<MangaDex>() != null
        // KMK <--

        // KMK -->
        val mangaList = screenModel.mangaPagerFlowFlow.collectAsLazyPagingItems()

        val isConfigurableSource = screenModel.source.anyIs<ConfigurableSource>()
        // KMK <--

        var showActions by remember { mutableStateOf(false) }
        var showDisplayModes by remember { mutableStateOf(false) }
        val rowsPreference = remember { Injekt.get<ExhPreferences>().enhancedEHentaiView() }
        val enhancedGalleries by remember { rowsPreference.changes() }.collectAsState(rowsPreference.get())
        val galleryRows = enhancedGalleries && screenModel.source is EHentai
        ShellActionSheet(
            visible = showActions,
            title = screenModel.source.name,
            actions = buildList {
                add(ShellSheetAction("Select manga", onClick = bulkFavoriteScreenModel::toggleSelectionMode))
                if (!galleryRows) add(ShellSheetAction("Display mode") { showDisplayModes = true })
                add(ShellSheetAction("Toggle incognito", onClick = screenModel::toggleIncognitoMode))
                add(ShellSheetAction("Open website", onClick = onWebViewClick))
                if (isConfigurableSource) {
                    add(ShellSheetAction("Source settings") { navigator.push(SourcePreferencesScreen(sourceId)) })
                }
                add(ShellSheetAction("Help", onClick = onHelpClick))
            },
            onDismissRequest = { showActions = false },
        )
        ChoiceSheet(
            visible = showDisplayModes,
            title = "Display mode",
            entries = listOf(
                LibraryDisplayMode.CompactGrid to "Compact covers",
                LibraryDisplayMode.ComfortableGrid to "Masonry",
                LibraryDisplayMode.ComfortableGridPanorama to "Original cover proportions",
                LibraryDisplayMode.CoverOnlyGrid to "Covers only",
                LibraryDisplayMode.List to "List",
            ),
            selected = screenModel.displayMode,
            onDismissRequest = { showDisplayModes = false },
            onSelect = { screenModel.displayMode = it },
        )
        ShellContentScaffold(
            title = screenModel.source.name,
            navigateUp = navigateUp,
            capContent = false,
            toasts = toasts,
            selection = if (!bulkFavoriteState.selectionMode) null else librarySelection(
                count = bulkFavoriteState.selection.size,
                running = bulkFavoriteState.isRunning,
                onAdd = bulkFavoriteScreenModel::addFavorite,
                onSelectAll = { mangaList.itemSnapshotList.items.forEach { bulkFavoriteScreenModel.select(it.value.first) } },
                onInvert = { bulkFavoriteScreenModel.reverseSelection(mangaList.itemSnapshotList.items.map { it.value.first }) },
                onEnd = { bulkFavoriteScreenModel.toggleSelectionMode(false) },
            ),
            actions = buildList {
                if (state.filterable) {
                    add(ShellTopAction("Filters", Icons.Outlined.FilterList, screenModel::openFilterSheet, active = state.filters.isNotEmpty()))
                }
                add(ShellTopAction("More", Icons.Outlined.MoreHoriz, { showActions = true }))
            },
            search = rememberTopBarSearch(
                query = state.toolbarQuery.orEmpty(),
                onQueryChange = screenModel::setToolbarQuery,
                placeholder = "Search ${screenModel.source.name}",
                onSearch = { screenModel.search() },
                onClose = { screenModel.setToolbarQuery(null) },
            ),
        ) { paddingValues ->
            BrowseSourceContent(
                source = screenModel.source,
                mangaList = mangaList,
                columns = screenModel.getColumnsPreference(LocalConfiguration.current.orientation),

                displayMode = screenModel.displayMode,
                galleryRows = galleryRows,
                toasts = toasts,
                contentPadding = paddingValues,
                onWebViewClick = onWebViewClick,
                onHelpClick = { uriHandler.openUri(Constants.URL_HELP) },
                onLocalSourceHelpClick = onHelpClick,
                onMangaClick = { manga ->
                    // KMK -->
                    if (bulkFavoriteState.selectionMode) {
                        bulkFavoriteScreenModel.toggleSelection(manga)
                    } else {
                        // KMK <--
                        navigator.push(
                            MangaScreen(
                                mangaId = manga.id,
                                // KMK -->
                                // Finding the entry to be merged to, so we don't want to expand description
                                // so that user can see the `Merge to another` button
                                fromSource = smartSearchConfig == null,
                                // KMK <--
                                smartSearchConfig = smartSearchConfig,
                            ),
                        )
                    }
                },
                onMangaLongClick = { manga ->
                    // KMK -->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (bulkFavoriteState.selectionMode) {
                        navigator.push(MangaScreen(manga.id, true))
                    } else {
                        // KMK <--
                        scope.launchIO {
                            val duplicates = screenModel.getDuplicateLibraryManga(manga)
                            when {
                                manga.favorite -> screenModel.setDialog(BrowseSourceScreenModel.Dialog.RemoveManga(manga))
                                duplicates.isNotEmpty() -> screenModel.setDialog(
                                    BrowseSourceScreenModel.Dialog.AddDuplicateManga(manga, duplicates),
                                )
                                else -> screenModel.addFavorite(manga)
                            }
                        }
                    }
                },
                // KMK -->
                selection = bulkFavoriteState.selection,
                selecting = bulkFavoriteState.selectionMode,
                // KMK <--
                listingHeader = {
                    LazyRow(
                        modifier = Modifier.restsWhile(bulkFavoriteState.selectionMode),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            vertical = 4.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            Chip(stringResource(MR.strings.popular), selected = state.listing == Listing.Popular, onClick = {
                                screenModel.resetFilters()
                                screenModel.setListing(Listing.Popular)
                            })
                        }
                        if (screenModel.source.supportsLatest) {
                            item {
                                Chip(stringResource(MR.strings.latest), selected = state.listing == Listing.Latest, onClick = {
                                    screenModel.resetFilters()
                                    screenModel.setListing(Listing.Latest)
                                })
                            }
                        }
                        state.savedSearches.forEach { saved ->
                            item(key = saved.id) {
                                Chip(saved.name, selected = (state.listing as? Listing.Search)?.savedSearchId == saved.id, onClick = {
                                    screenModel.onSavedSearch(saved) { context.toast(it) }
                                })
                            }
                        }
                    }
                },
            )
        }

        val onDismissRequest = { screenModel.setDialog(null) }
        when (val dialog = state.dialog) {
            is BrowseSourceScreenModel.Dialog.Filter -> {
                SourceFilterDialog(
                    onDismissRequest = onDismissRequest,
                    filters = state.filters,
                    onReset = screenModel::resetFilters,
                    onFilter = { screenModel.search(filters = state.filters) },
                    onUpdate = screenModel::setFilters,
                    // SY -->
                    startExpanded = screenModel.startExpanded,
                    onSave = screenModel::onSaveSearch,
                    savedSearches = state.savedSearches,
                    onSavedSearch = { search ->
                        screenModel.onSavedSearch(search) {
                            context.toast(it)
                        }
                    },
                    onSavedSearchPress = screenModel::onSavedSearchPress,
                    // KMK -->
                    onSavedSearchPressDesc = stringResource(KMR.strings.saved_searches_delete),
                    // KMK <--
                    openMangaDexRandom = if (/* KMK --> */ isMangaDex /* KMK <-- */) {
                        {
                            screenModel.onMangaDexRandom {
                                navigator.replace(
                                    BrowseSourceScreen(
                                        sourceId,
                                        "id:$it",
                                    ),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    openMangaDexFollows = if (/* KMK --> */ isMangaDex /* KMK <-- */) {
                        {
                            // KMK -->
                            // navigator.replace(MangaDexFollowsScreen(sourceId))
                            navigator.push(MangaDexFollowsScreen(sourceId))
                            // KMK <--
                        }
                    } else {
                        null
                    },
                    // SY <--
                )
            }
            is BrowseSourceScreenModel.Dialog.AddDuplicateManga -> {
                DuplicateMangaDialog(
                    duplicates = dialog.duplicates,
                    onDismissRequest = onDismissRequest,
                    onConfirm = { screenModel.addFavorite(dialog.manga) },
                    onOpenManga = { navigator.push(MangaScreen(it.id)) },
                    onMigrate = { screenModel.setDialog(BrowseSourceScreenModel.Dialog.Migrate(dialog.manga, it)) },
                    // KMK -->
                    targetManga = dialog.manga,
                    // KMK <--
                )
            }

            is BrowseSourceScreenModel.Dialog.Migrate -> {
                MigrateMangaDialog(
                    current = dialog.current,
                    target = dialog.target,
                    // Initiated from the context of [dialog.target] so we show [dialog.current].
                    onClickTitle = { navigator.push(MangaScreen(dialog.current.id)) },
                    onDismissRequest = onDismissRequest,
                )
            }
            is BrowseSourceScreenModel.Dialog.RemoveManga -> {
                RemoveMangaDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = {
                        screenModel.changeMangaFavorite(dialog.manga)
                    },
                    mangaToRemove = dialog.manga,
                )
            }
            is BrowseSourceScreenModel.Dialog.ChangeMangaCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = { navigator.push(CategoryScreen()) },
                    onConfirm = { include, _ ->
                        screenModel.changeMangaFavorite(dialog.manga)
                        screenModel.moveMangaToCategories(dialog.manga, include)
                    },
                )
            }
            is BrowseSourceScreenModel.Dialog.CreateSavedSearch -> SavedSearchCreateDialog(
                onDismissRequest = onDismissRequest,
                currentSavedSearches = dialog.currentSavedSearches,
                saveSearch = screenModel::saveSearch,
            )
            is BrowseSourceScreenModel.Dialog.DeleteSavedSearch -> SavedSearchDeleteDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                deleteSavedSearch = {
                    screenModel.deleteSearch(dialog.idToDelete)
                },
            )
            else -> {}
        }

        // KMK -->
        // Bulk-favorite actions only
        BulkFavoriteDialogs(
            bulkFavoriteScreenModel = bulkFavoriteScreenModel,
            dialog = bulkFavoriteState.dialog,
        )
        // KMK <--

        LaunchedEffect(Unit) {
            queryEvent.receiveAsFlow()
                .collectLatest {
                    when (it) {
                        is SearchType.Genre -> screenModel.searchGenre(it.txt)
                        is SearchType.Text -> screenModel.search(it.txt)
                    }
                }
        }
    }

    suspend fun search(query: String) = queryEvent.send(SearchType.Text(query))
    suspend fun searchGenre(name: String) = queryEvent.send(SearchType.Genre(name))

    companion object {
        private val queryEvent = Channel<SearchType>()
    }

    sealed class SearchType(val txt: String) {
        class Text(txt: String) : SearchType(txt)
        class Genre(txt: String) : SearchType(txt)
    }
}
