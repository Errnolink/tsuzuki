package dev.errnolink.tsuzuki.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.Search
import dev.errnolink.tsuzuki.designsystem.SectionHeader
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberMorphingSearchState
import dev.errnolink.tsuzuki.ui.shell.CoverTile
import eu.kanade.presentation.browse.FeedItemUI
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover

internal fun browseShelfCardWidthDp(maxWidthDp: Float, spacingDp: Float = 12f): Float =
    ((maxWidthDp - 20f) / 2.2f - spacingDp).coerceIn(112f, 180f)

/** Sideways shelves end in half a cover, so it shows that they go on. */
internal fun shelfCoverWidth(screen: Dp, wanted: Dp): Dp {
    val whole = (screen / wanted).toInt().coerceAtLeast(2)
    return (screen / (whole + 0.4f)).coerceIn(wanted * 0.8f, wanted * 1.25f)
}

@Composable
fun BrowseHomeScreen(tab: Tab) {
    val navigator = LocalNavigator.currentOrThrow
    val screenModel = tab.rememberScreenModel { BrowseHomeScreenModel() }
    val state by screenModel.state.collectAsState()
    val feedScreenModel = tab.rememberScreenModel { eu.kanade.tachiyomi.ui.browse.feed.FeedScreenModel() }
    val feedState by feedScreenModel.state.collectAsState()


    // N14: every tab root carries the tab bar's search circle (the collapsed bar keeps two
    // controls). Browse's field submits into Global search (round-10 pattern).
    var browseQuery by rememberSaveable { mutableStateOf("") }
    val browseSearchState = rememberMorphingSearchState()
    val browseSearch = TopBarSearch(
        state = browseSearchState,
        query = browseQuery,
        onQueryChange = { browseQuery = it },
        placeholder = "Search every source",
        onSearch = {
            if (browseQuery.isNotBlank()) {
                navigator.push(GlobalSearchScreen(browseQuery))
                // Kasane clears the field on search: the pushed page owns the query now.
                browseSearchState.collapse()
                browseQuery = ""
            }
        },
        onClose = { browseQuery = "" },
    )
    // BRW-01: the inline field is gone; reselecting the Browse tab is the keyboard path to the
    // bottom search field.
    LaunchedEffect(tab.key) {
        HomeScreen.reselectEvents.collect { if (it == tab.key) browseSearch.state.expand() }
    }

    BlendBrowse(state, feedState.items.orEmpty(), screenModel, browseSearch)
}

internal fun LazyListScope.savedSearches(
    feedItems: List<FeedItemUI>,
    selectedSourceId: Long?,
    onOpen: (Manga) -> Unit,
) {
    if (feedItems.isEmpty()) return
    item(key = "saved-searches-header") { BrowseSectionHeader(title = "Saved searches") }
    items(feedItems, key = { "feed-${it.feed.id}" }) { feedItem ->
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(
                Modifier.padding(horizontal = TsuzukiSpacing.gutter, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    TsuzukiIcons.Bookmark,
                    null,
                    Modifier.size(14.dp),
                    tint = TsuzukiTheme.colors.secondary,
                )
                TsuzukiText(
                    feedItem.title,
                    style = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            val results = feedItem.results.orEmpty()
            if (results.isNotEmpty()) {
                BrowseShelfRow(
                    shelfKey = "${feedItem.feed.id}:$selectedSourceId",
                    items = results,
                    onClick = onOpen,
                )
            }
        }
    }
}

/** A section's name, with a way in to all of it or a control beside the name. */
@Composable
internal fun BrowseSectionHeader(title: String, onSeeAll: (() -> Unit)? = null, beside: (@Composable () -> Unit)? = null) {
    if (beside != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = TsuzukiSpacing.gutter), verticalAlignment = Alignment.CenterVertically) {
            TsuzukiText(
                title,
                Modifier.weight(1f, fill = false).padding(vertical = 6.dp),
                BrowseHeadingStyle,
                TsuzukiTheme.colors.text,
            )
            beside()
        }
        return
    }
    SectionHeader(
        title,
        Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .clickable(enabled = onSeeAll != null, role = Role.Button) { onSeeAll?.invoke() }
            .padding(horizontal = TsuzukiSpacing.gutter, vertical = 6.dp),
        titleStyle = BrowseHeadingStyle,
        titleColor = TsuzukiTheme.colors.text,
        onAction = onSeeAll,
        actionChevron = onSeeAll != null,
    )
}

internal val BrowseHeadingStyle: TextStyle
    @Composable get() = TsuzukiTheme.typography.headline.copy(fontFamily = TsuzukiTheme.typography.title3.fontFamily, fontWeight = TsuzukiTheme.typography.title3.fontWeight)

/** A title under a cover, the way the Library draws it: the same size and weight, two lines at most. */
@Composable
internal fun BrowseCoverTitle(title: String, modifier: Modifier = Modifier) {
    TsuzukiText(
        title,
        modifier,
        style = TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BrowseShelf(
    title: String,
    onSeeAll: (() -> Unit)?,
    shelfKey: Any?,
    items: List<Manga>,
    onClick: (Manga) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        BrowseSectionHeader(title, onSeeAll)
        BrowseShelfRow(
            shelfKey = shelfKey,
            items = items,
            onClick = onClick,
        )
    }
}

@Composable
private fun BrowseShelfRow(
    shelfKey: Any?,
    items: List<Manga>,
    onClick: (Manga) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val spacing = TsuzukiLayout.gridColumnGap
        val cardWidth = shelfCoverWidth(maxWidth, TsuzukiLayout.shelfCover)
        val state = rememberSaveable(shelfKey, saver = LazyListState.Saver) { LazyListState() }
        LazyRow(
            state = state,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = TsuzukiLayout.gridEdge),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            flingBehavior = rememberSnapFlingBehavior(lazyListState = state),
        ) {
            items(items, key = { it.id }) { manga ->
                BrowseShelfCard(
                    manga = manga,
                    width = cardWidth,
                    onClick = { onClick(manga) },
                )
            }
        }
    }
}

@Composable
private fun BrowseShelfCard(
    manga: Manga,
    width: Dp,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(width)
            .clickable(onClick = onClick),
    ) {
        CoverTile(
            cover = manga.asMangaCover(),
            title = manga.title,
            modifier = Modifier.fillMaxWidth().height(width * 1.5f),
            shape = RoundedCornerShape(TsuzukiCorners.cover),
            inLibraryCheck = manga.favorite,
        )
        // The Library's room under a cover: 5 dp, the two lines, then the grid's word gap.
        BrowseCoverTitle(
            manga.title,
            Modifier.padding(top = 5.dp, bottom = TsuzukiLayout.gridWordsGap),
        )
    }
}

@Composable
internal fun BrowseUpdateTag() {
    val tint = TsuzukiTheme.colors.warning
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(tint.copy(alpha = 0.18f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        TsuzukiText(
            "UPDATE",
            style = TsuzukiTheme.typography.caption2.copy(fontWeight = FontWeight.Bold),
            color = tint,
        )
    }
}
