package dev.errnolink.tsuzuki.ui.browse

import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.ui.shell.CoverChoice
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import dev.errnolink.tsuzuki.designsystem.EmptyTextAction
import dev.errnolink.tsuzuki.designsystem.Heart
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.selectionFill
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.ui.library.levelled
import dev.errnolink.tsuzuki.ui.library.listColumns
import dev.errnolink.tsuzuki.ui.shell.ShellError
import dev.errnolink.tsuzuki.designsystem.ToastAction
import dev.errnolink.tsuzuki.designsystem.ToastHostState

import dev.errnolink.tsuzuki.ui.shell.MangaCellSkeleton
import dev.errnolink.tsuzuki.ui.shell.ShellCover
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellList
import dev.errnolink.tsuzuki.ui.shell.ShellMangaTile
import dev.errnolink.tsuzuki.ui.shell.PullLoad
import dev.errnolink.tsuzuki.ui.shell.ShellRefresh
import dev.errnolink.tsuzuki.ui.shell.sourceWords
import dev.errnolink.tsuzuki.ui.shell.words
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.tabPageWidth
import dev.errnolink.tsuzuki.data.library.MissReason
import eu.kanade.tachiyomi.util.system.isOnline
import dev.errnolink.tsuzuki.ui.shell.SourceAppendSkeleton
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.source.Source
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.metadata.metadata.RaisedSearchMetadata
import tachiyomi.data.source.NoResultsException
import tachiyomi.domain.storage.service.StorageManager

import kotlinx.coroutines.flow.StateFlow
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.source.model.StubSource
import tachiyomi.source.local.LocalSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.core.common.storage.displayablePath

/** Nothing found is no failure, and the page says it. */
@Composable
private fun LoadState.pullLoad(source: String): PullLoad = when (this) {
    is LoadState.Loading -> PullLoad.Working
    is LoadState.NotLoading -> PullLoad.Idle
    is LoadState.Error -> {
        val reason = MissReason.of(error, LocalContext.current.isOnline()).words(source.ifEmpty { null })
        if (error is NoResultsException) PullLoad.Idle else PullLoad.Failed(reason)
    }
}

@Composable
fun BrowseSourceContent(
    source: Source?,
    mangaList: LazyPagingItems<StateFlow<Pair<Manga, RaisedSearchMetadata?>>>,
    columns: GridCells,

    displayMode: LibraryDisplayMode,
    toasts: ToastHostState,
    contentPadding: PaddingValues,
    onWebViewClick: (() -> Unit)?,
    onHelpClick: (() -> Unit)?,
    onLocalSourceHelpClick: (() -> Unit)?,
    onMangaClick: (Manga) -> Unit,
    onMangaLongClick: (Manga) -> Unit,
    selection: List<Manga>,
    selecting: Boolean = selection.isNotEmpty(),
    listingHeader: (@Composable () -> Unit)? = null,
    /** A row with the facts of each gallery, in place of [displayMode]. */
    galleryRows: Boolean = false,
) {
    val context = LocalContext.current
    val selectedIds = remember(selection) { selection.mapTo(HashSet()) { it.id } }
    val error = (mangaList.loadState.refresh as? LoadState.Error) ?: (mangaList.loadState.append as? LoadState.Error)
    // A pull that fails says so in the gap it opened.
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(mangaList.loadState.refresh) { if (mangaList.loadState.refresh is LoadState.NotLoading) pulled = false }
    LaunchedEffect(error) {
        if (error != null && error === mangaList.loadState.refresh && pulled) {
            pulled = false
        } else if (error != null && mangaList.itemCount > 0) {
            toasts.show(
                with(context) { error.error.formattedMessage },
                action = ToastAction(context.stringResource(MR.strings.action_retry)) { mangaList.retry() },
            )
        }
    }

    val rowColumns = if (galleryRows && fitsWide()) listColumns(tabPageWidth().value, LocalDensity.current.fontScale) else 1
    val gridEdge = if (galleryRows || displayMode == LibraryDisplayMode.List) TsuzukiTheme.spacing.gutter else TsuzukiLayout.gridEdge
    val cells = remember(columns, displayMode, galleryRows, rowColumns) {
        if (galleryRows) StaggeredGridCells.Fixed(rowColumns)
        else if (displayMode == LibraryDisplayMode.List) StaggeredGridCells.Fixed(1)
        else object : StaggeredGridCells {
            override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): IntArray =
                with(columns) { calculateCrossAxisCellSizes(availableSize, spacing) }.toIntArray().levelled()
        }
    }
    val listingCache = remember { uy.kohesive.injekt.Injekt.get<dev.errnolink.tsuzuki.data.listing.ListingCache>() }
    val gridState = rememberLazyStaggeredGridState()
    val name = source?.name.orEmpty()
    ShellRefresh(
        load = mangaList.loadState.refresh.pullLoad(name),
        words = sourceWords(name),
        list = gridState,
        onRefresh = {
            pulled = true
            source?.let { listingCache.forget(it.id) }
            mangaList.refresh()
        },
        enabled = !selecting,
        top = contentPadding.calculateTopPadding() - 8.dp,
    ) {
        LazyVerticalStaggeredGrid(
            state = gridState,
            flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
            columns = cells,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = gridEdge,
                end = gridEdge,
                top = contentPadding.calculateTopPadding(),
                bottom = contentPadding.calculateBottomPadding(),
            ),
            horizontalArrangement = Arrangement.spacedBy(if (galleryRows) 28.dp else TsuzukiLayout.gridColumnGap),
            verticalItemSpacing = if (galleryRows) 14.dp else TsuzukiLayout.gridRowGap,
        ) {
            if (listingHeader != null) {
                item("source-listing-header", span = StaggeredGridItemSpan.FullLine) {
                    listingHeader()
                }
            }
            if (mangaList.itemCount == 0) {
                if (mangaList.loadState.refresh is LoadState.Loading) {
                    items(
                        count = 12,
                        key = { "browse-skeleton-$it" },
                        contentType = { "manga-skeleton" },
                    ) { index ->
                        if (galleryRows) GalleryRowSkeleton(index) else MangaCellSkeleton(displayMode, index)
                    }
                } else {
                    item("source-status", span = StaggeredGridItemSpan.FullLine) {
                        if (source is LocalSource) {
                            val localDir = remember { Injekt.get<StorageManager>().getLocalSourceDirectory() }
                            ShellEmpty(
                                "Your local library is empty",
                                "Create one folder per manga inside ${localDir?.displayablePath ?: "the local source folder"} and put your chapter files or archives in it.",
                            ) {
                                onLocalSourceHelpClick?.let { PillButton("Open the guide", it, prominent = false) }
                            }
                        } else {
                            val failed = error?.takeIf { it.error !is NoResultsException }
                            if (failed != null) {
                                ShellError(
                                    "Couldn't load this page",
                                    with(context) { failed.error.formattedMessage },
                                    onRetry = { mangaList.refresh() },
                                    retryProminent = false,
                                    secondaryActions = buildList {
                                        onWebViewClick?.let { add(EmptyTextAction("Open website", it)) }
                                        onHelpClick?.let { add(EmptyTextAction("Help", it)) }
                                    },
                                )
                            } else {
                                ShellEmpty(
                                    "No results",
                                    "Try another search or catalog filter.",
                                    action = { PillButton("Retry", mangaList::refresh, prominent = false) },
                                    secondaryActions = buildList {
                                        onWebViewClick?.let { add(EmptyTextAction("Open website", it)) }
                                        onHelpClick?.let { add(EmptyTextAction("Help", it)) }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            items(
                count = mangaList.itemCount,
                key = { index -> mangaList.peek(index)?.value?.first?.id ?: "source-placeholder-$index" },
                contentType = { "manga" },
            ) { index ->
                val entry = mangaList[index] ?: return@items
                val pair by entry.collectAsState()
                val manga = pair.first
                val selected = manga.id in selectedIds
                if (galleryRows) {
                    GalleryRow(manga, pair.second as? EHentaiSearchMetadata, selected, selecting, { onMangaClick(manga) }, { onMangaLongClick(manga) })
                    return@items
                }
                val colors = TsuzukiTheme.colors
                Column(Modifier.combinedClickable(onClick = { onMangaClick(manga) }, onLongClick = { onMangaLongClick(manga) })) {
                    when (displayMode) {
                        LibraryDisplayMode.List -> Row(
                            Modifier.clip(RoundedCornerShape(TsuzukiCorners.field))
                                .background(colors.grouped, RoundedCornerShape(TsuzukiCorners.field))
                                .selectionFill(selected)
                                .padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selecting) {
                                SelectionMark(selected, Modifier.size(24.dp))
                            }
                            ShellCover(manga.asMangaCover(), manga.title, Modifier.width(TsuzukiLayout.rowCover), fixedRatio = 2f / 3f, hero = false)
                            TsuzukiText(manga.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        LibraryDisplayMode.CoverOnlyGrid -> Box {
                            ShellCover(manga.asMangaCover(), manga.title)
                            if (manga.favorite) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).padding(7.dp).size(24.dp)
                                        .background(colors.elevated, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(TsuzukiIcons.Heart, "In library", Modifier.size(14.dp), tint = colors.accent)
                                }
                            }
                            CoverChoice(selecting, selected)
                        }
                        else -> ShellMangaTile(manga, selected, selecting)
                    }
                }
            }
            if (mangaList.loadState.append is LoadState.Loading) {
                item("source-more", span = StaggeredGridItemSpan.FullLine) { SourceAppendSkeleton() }
            }
        }
    }
}

@Composable
internal fun MissingSourceScreen(source: StubSource, navigateUp: () -> Unit) {
    ShellList(source.name, navigateUp = navigateUp, capContent = false) {
        item("missing-source") {
            ShellEmpty("Source unavailable", stringResource(MR.strings.source_not_installed, source.toString()))
        }
    }
}
