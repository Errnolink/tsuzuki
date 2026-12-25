package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.errnolink.tsuzuki.designsystem.CoverArrivalState
import dev.errnolink.tsuzuki.designsystem.CoverImage
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.SkeletonCover
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import dev.errnolink.tsuzuki.designsystem.tonal
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCover
import dev.errnolink.tsuzuki.mangabaka.covers.BakaSeries
import dev.errnolink.tsuzuki.ui.details.DetailIcon
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/** What the grid needs to know beside the covers. */
internal class CoverGrid(
    val state: CoverState,
    val manga: Manga,
    /** All languages on view, each with all its covers. */
    val shelves: List<CoverShelf>,
    /** The cover on view above. It is out of its place in the grid, so no cover is there twice. */
    val lifted: String,
    /** The cover on its way up. */
    val away: String?,
    val arrivals: CoverArrivalState,
    /** Whether the page of covers is open, not only looking out from below. */
    val open: Boolean,
    /** Whether tiles may glide to a new place. Not while the whole grid moves with the finger. */
    val glides: Boolean,
    val actions: CoverActions,
    val onOpen: (CoverItem, LayoutCoordinates) -> Unit,
)

/** The covers under the lifted one, whole and by volume. */
internal fun LazyGridScope.coverGrid(grid: CoverGrid) {
    val state = grid.state
    when (state.news) {
        CoverNews.None -> Unit
        CoverNews.Loading -> items(9, key = { "waiting-$it" }) { SkeletonCover(Modifier.fillMaxWidth().aspectRatio(SlotRatio)) }
        CoverNews.Offline -> wide("offline") {
            Notice(CoverSymbols.Offline, stringResource(MR.strings.tsuzuki_covers_not_loaded)) {
                PillButton(stringResource(MR.strings.action_retry), grid.actions.retry)
            }
        }
        CoverNews.Asking -> {
            wide("which") { Heading(stringResource(MR.strings.tsuzuki_which_title), first = true) }
            items(state.candidates, key = { "series-${it.id}" }, span = { GridItemSpan(if (maxLineSpan >= 6) maxLineSpan / 2 else maxLineSpan) }) { Candidate(it, grid.actions.confirm) }
            wide("no-series") {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { PillButton(stringResource(MR.strings.tsuzuki_none_of_these), { grid.actions.confirm(null) }, prominent = false) }
            }
        }
        CoverNews.Declined -> noneChosen(grid)
        CoverNews.Ready -> if (!state.hasMore) {
            if (grid.open) wide("none") { Notice(CoverSymbols.Picture, stringResource(MR.strings.tsuzuki_no_covers)) }
        } else if (state.covers.isEmpty()) {
            noneChosen(grid)
        } else {
            val own = state.current == null && grid.lifted != CoverItem.Own
            state.credit?.let { credit -> creditLine(grid, credit, own) }
            // What isn't of any one volume stands with the first language, so that it doesn't have a line for itself.
            if (state.credit == null) grid.shelves.firstOrNull()?.let { heading(grid, it, state.follows != null || own) }
            state.follows?.let { follows ->
                item(FollowTile) { Glides(grid) { MatchTile(grid, follows) } }
            }
            if (own) {
                item(CoverItem.Own) { Glides(grid) { Tile(grid, CoverItem(null, true), grid.manga.asMangaCover(), stringResource(MR.strings.tsuzuki_cover)) } }
            }
            grid.shelves.forEachIndexed { index, shelf ->
                val covers = shelf.covers.filter { it.id != grid.lifted }
                if (index > 0) heading(grid, shelf, false)
                items(covers, key = { it.id }) { artwork ->
                    Glides(grid) { Tile(grid, CoverItem(artwork, artwork.id == state.current?.id), artwork.thumbnailUrl, coverName(artwork)) }
                }
            }
        }
    }
}

/** The language of a shelf, when there are several. One whose only cover is lifted needs none, unless [others] stand there. */
private fun LazyGridScope.heading(grid: CoverGrid, shelf: CoverShelf, others: Boolean) {
    if (grid.shelves.size < 2 || (!others && shelf.covers.none { it.id != grid.lifted })) return
    wide("language-${shelf.language}") {
        Heading(languageName(shelf.language), first = shelf === grid.shelves.first())
    }
}

@Composable
private fun Heading(text: String, first: Boolean, modifier: Modifier = Modifier) = TsuzukiText(
    text,
    // More room above than below, so that it belongs to its own covers and not to those before.
    modifier.padding(top = if (first) 0.dp else 16.dp).semantics { heading() },
    TsuzukiTheme.typography.sectionHeader,
    TsuzukiTheme.colors.secondary,
)

/** The reader's word left no covers, and can be taken back. */
private fun LazyGridScope.noneChosen(grid: CoverGrid) = wide("declined") {
    Notice(CoverSymbols.Picture, stringResource(MR.strings.tsuzuki_no_covers)) {
        PillButton(stringResource(MR.strings.tsuzuki_search_again), grid.actions.askAgain, prominent = false)
    }
}

/** Whose covers these are stands on the line of the first language. */
private fun LazyGridScope.creditLine(grid: CoverGrid, credit: CoverCredit, own: Boolean) = wide("credit") {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val shelf = grid.shelves.firstOrNull()
        val named = shelf != null && grid.shelves.size > 1 && (own || shelf.covers.any { it.id != grid.lifted })
        if (named) Heading(languageName(shelf!!.language), first = true, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
        Credit(credit, grid.actions)
    }
}

/** Leads to the series at MangaBaka, and where the reader had chosen it, to another choice. */
@Composable
private fun Credit(credit: CoverCredit, actions: CoverActions) {
    var open by remember { mutableStateOf(false) }
    val from = rememberMenuMorphSource()
    val label = stringResource(MR.strings.tsuzuki_covers_from_mangabaka)
    Box(Modifier.menuMorphSource(from)) {
        Box(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { if (credit.byHand) open = true else actions.openCredit(credit.url) },
            Alignment.CenterEnd,
        ) {
            TsuzukiText(label, style = TsuzukiTheme.typography.footnote, color = TsuzukiTheme.colors.accent)
        }
        PullDownMenu(open, { open = false }, paneTitle = label, morphSource = from) {
            PullDownMenuItem(stringResource(MR.strings.tsuzuki_open_on_mangabaka), { open = false; actions.openCredit(credit.url) })
            PullDownMenuItem(stringResource(MR.strings.tsuzuki_another_title), { open = false; actions.askAgain() })
        }
    }
}

/** A series the title may be. Its writers and year tell it from others of the same name. */
@Composable
private fun Candidate(series: BakaSeries, onChoose: (BakaSeries) -> Unit) {
    var ratio by remember(series.id) { mutableStateOf(SlotRatio) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { onChoose(series) }.padding(vertical = 4.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.width(64.dp).aspectRatio(SlotRatio), Alignment.Center) {
            Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < SlotRatio).clip(coverShape()).background(TsuzukiTheme.colors.tonal)) {
                AsyncImage(
                    BakaCover.sized(series.cover, 240),
                    null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    onSuccess = { it.result.image.run { if (width > 0 && height > 0) ratio = width.toFloat() / height } },
                )
            }
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            TsuzukiText(series.title, style = TsuzukiTheme.typography.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            series.authors.takeIf { it.isNotEmpty() }?.let {
                TsuzukiText(it.joinToString(), style = TsuzukiTheme.typography.footnote, color = TsuzukiTheme.colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            listOfNotNull(typeName(series.type), series.year?.toString()).takeIf { it.isNotEmpty() }?.let {
                TsuzukiText(it.joinToString(), style = TsuzukiTheme.typography.footnote, color = TsuzukiTheme.colors.secondary)
            }
        }
    }
}

@Composable
private fun typeName(type: String?): String? = when (type) {
    "manga" -> stringResource(SYMR.strings.entry_type_manga)
    "manhwa" -> stringResource(SYMR.strings.entry_type_manhwa)
    "manhua" -> stringResource(SYMR.strings.entry_type_manhua)
    else -> null
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key, span = { GridItemSpan(maxLineSpan) }) { content() }

/** A cover that was put back comes in where the next one was taken from. */
@Composable
private fun LazyGridItemScope.Glides(grid: CoverGrid, content: @Composable () -> Unit) {
    val still = TsuzukiTheme.motion.reduced
    Box(
        Modifier.animateItem(
            fadeInSpec = if (still) null else tween(M3Motion.Short4),
            placementSpec = if (still || !grid.glides) null else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold),
            fadeOutSpec = if (still) null else tween(M3Motion.Short3),
        ),
    ) { content() }
}

/** The filter for the languages that aren't on view, or null when there are none. */
@Composable
internal fun LanguageFilter(others: List<String>, added: List<String>, onAdded: (List<String>) -> Unit, holder: @Composable (@Composable () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val from = rememberMenuMorphSource()
    val label = stringResource(MR.strings.tsuzuki_other_languages)
    Box(Modifier.menuMorphSource(from)) {
        holder { DetailIcon(label, CoverSymbols.Languages, { open = true }) }
        PullDownMenu(open, { open = false }, paneTitle = label, morphSource = from) {
            others.forEach { language ->
                PullDownMenuItem(
                    languageName(language),
                    { onAdded(if (language in added) added - language else added + language) },
                    selected = language in added,
                    toggle = true,
                )
            }
        }
    }
}

@Composable
internal fun languageName(language: String?): String = language?.let { code ->
    LocaleHelper.getLocalizedDisplayName(languageTag(code)).replaceFirstChar { it.uppercase() }
} ?: stringResource(MR.strings.tsuzuki_other_languages)

/** MangaDex has names of its own for some languages; "es-la" is Latin America there, not Laos. */
internal fun languageTag(code: String): String = when {
    code == "zh" -> "zh-Hans"
    code == "zh-hk" -> "zh-Hant"
    code == "es-la" -> "es-419"
    code.endsWith("-ro") -> code.removeSuffix("-ro") + "-Latn"
    else -> code
}

/** The mark of the choice in use runs around the picture, not over it. */
@Composable
private fun Modifier.ring(on: Boolean): Modifier =
    if (on) border(2.dp, TsuzukiTheme.colors.accent, RoundedCornerShape(TsuzukiCorners.cover + 4.dp)).padding(4.dp) else this

@Composable
private fun TileName(label: String, on: Boolean) = TsuzukiText(
    label,
    Modifier.fillMaxWidth(),
    TsuzukiTheme.typography.footnote.copy(textAlign = TextAlign.Center),
    if (on) TsuzukiTheme.colors.accent else TsuzukiTheme.colors.secondary,
    maxLines = 2,
)

@Composable
private fun Tile(grid: CoverGrid, item: CoverItem, picture: Any, label: String) {
    var at by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var ratio by remember(item.key) { mutableStateOf(SlotRatio) }
    var loaded by remember(item.key) { mutableStateOf(false) }
    var failed by remember(item.key) { mutableStateOf(false) }
    var attempt by remember(item.key) { mutableIntStateOf(0) }
    val current = stringResource(MR.strings.tsuzuki_current_cover)
    // While the cover follows the chapters, that is the choice, and not the volume it has come to.
    val chosen = item.current && grid.state.follows != true
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Every cover stands on the same line, whatever its shape.
        Box(Modifier.fillMaxWidth().aspectRatio(SlotRatio), Alignment.BottomCenter) {
            CoverImage(
                imageKey = item.key,
                aspectRatio = ratio,
                loaded = loaded,
                arrivals = grid.arrivals,
                label = if (item.current) "$label, $current" else label,
                onClick = { at?.let { grid.onOpen(item, it) } },
                modifier = Modifier.alpha(if (grid.away == item.key) 0f else 1f).semantics { selected = chosen }.ring(chosen),
            ) {
                key(attempt) {
                    AsyncImage(
                        picture,
                        null,
                        Modifier.fillMaxSize().onGloballyPositioned { at = it },
                        contentScale = ContentScale.Fit,
                        onSuccess = {
                            it.result.image.run { if (width > 0 && height > 0) ratio = width.toFloat() / height }
                            loaded = true
                        },
                        onError = { failed = true },
                    )
                }
            }
            if (failed && grid.away != item.key) CoverRetry { failed = false; attempt++ }
        }
        TileName(label, chosen)
    }
}

/** The choice that has no cover of its own. It carries none either, so that no cover is seen twice. */
@Composable
private fun MatchTile(grid: CoverGrid, on: Boolean) {
    val label = stringResource(MR.strings.tsuzuki_match_my_chapter)
    val colors = TsuzukiTheme.colors
    val change = if (TsuzukiTheme.motion.reduced) snap() else tween<Color>(M3Motion.Short4)
    val ground by animateColorAsState(if (on) colors.accent else colors.tonal, change, label = "ground")
    val ink by animateColorAsState(if (on) colors.onAccent else colors.text, change, label = "ink")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(SlotRatio).clip(coverShape()).background(ground)
                .clickable(enabled = !grid.state.busy, role = Role.RadioButton) { if (!on) grid.actions.follow() }
                .semantics { contentDescription = label; selected = on },
            Alignment.Center,
        ) {
            Icon(CoverSymbols.Follow, null, Modifier.fillMaxWidth(0.5f).aspectRatio(1f), tint = ink)
        }
        TileName(label, on)
    }
}

@Composable
private fun Notice(icon: ImageVector, text: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(40.dp), tint = TsuzukiTheme.colors.secondary)
        TsuzukiText(text, style = TsuzukiTheme.typography.headline.copy(textAlign = TextAlign.Center))
        action?.invoke()
    }
}

private const val FollowTile = "match-my-chapter"
private const val SlotRatio = 2f / 3f
