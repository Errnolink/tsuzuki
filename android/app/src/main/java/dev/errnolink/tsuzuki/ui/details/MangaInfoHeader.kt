package dev.errnolink.tsuzuki.ui.details

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.rememberConstraintsSizeResolver
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import dev.errnolink.tsuzuki.designsystem.ChevronRight
import dev.errnolink.tsuzuki.designsystem.ContextMenu
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.CoverImage
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.details.covers.coverOrigin
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.rememberCoverArrivalState
import dev.errnolink.tsuzuki.mangadex.rememberMangaDexHeroStats
import dev.errnolink.tsuzuki.reader.readerFallbackOrigin
import dev.errnolink.tsuzuki.ui.motion.mangaHeroTarget
import dev.errnolink.tsuzuki.ui.shell.LocalShellArrivals
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.system.copyToClipboard
import java.util.Locale
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun MangaInfoBox(
    isTabletUi: Boolean,
    appBarPadding: Dp,
    manga: Manga,
    sourceName: String,
    isStubSource: Boolean,
    isSourceIncognito: Boolean,
    onCoverClick: () -> Unit,
    doSearch: (query: String, global: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    coverRatio: MutableFloatState,
    showMangaDexRating: Boolean = false,
    mergedSourceCount: Int = 0,
    onRatingClick: () -> Unit = {},
    onCoverLoaded: () -> Unit = {},
    /** The width of the pane this stands in, where that is not the screen's. */
    paneWidth: Dp? = null,
    /** Directly under the words, where their column is wide enough for it; as long as the cover leaves room. */
    story: (@Composable () -> Unit)? = null,
    /** Stands at the foot of the cover, under the [story]. */
    foot: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val inner = (paneWidth ?: LocalConfiguration.current.screenWidthDp.dp) - TsuzukiTheme.spacing.gutter * 2
    val wished = besideCoverWidth(inner, LocalDensity.current.fontScale)
    // A low screen has to show the actions under the cover too.
    val coverWidth = if (fitsWide()) minOf(wished, LocalConfiguration.current.screenHeightDp.dp * 0.4f, if (paneWidth == null) 232.dp else wished) else wished
    val wordsWidth = inner - coverWidth - TsuzukiLayout.besideGap
    Row(
        modifier.fillMaxWidth().then(if (foot == null) Modifier.height(IntrinsicSize.Min) else Modifier)
            .padding(start = TsuzukiTheme.spacing.gutter, end = TsuzukiTheme.spacing.gutter, top = appBarPadding + 2.dp),
        horizontalArrangement = Arrangement.spacedBy(TsuzukiLayout.besideGap),
        // In a pane of its own the words end with the cover, so the actions follow both.
        verticalAlignment = if (paneWidth != null) Alignment.Bottom else Alignment.Top,
    ) {
        val knownRatio = remember(manga.id) { knownCoverRatio(manga.id) }
        var ratio by remember(manga.id) { mutableFloatStateOf(detailsCoverRatio(knownRatio)) }
        DetailsCoverSlot(centered = false, ratio = ratio, besideWidth = coverWidth) { slot ->
            DetailsCover(
                cover = manga.asMangaCover(),
                title = manga.title,
                ratio = ratio,
                onClick = onCoverClick,
                modifier = slot,
                onCoverDecoded = { height, width ->
                    coverRatio.floatValue = height.toFloat() / width
                    if (knownRatio == null) ratio = detailsCoverRatio(width.toFloat() / height)
                },
                onLoaded = onCoverLoaded,
            )
        }
        WordsBesideCover(if (foot == null) 0.dp else coverWidth / ratio.coerceAtLeast(2f / 3f), story, foot, Modifier.weight(1f)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            var titleExpanded by rememberSaveable(manga.id) { mutableStateOf(false) }
            ContextMenu(
                manga.title,
                listOf(
                    ContextMenuAction(stringResource(MR.strings.tsuzuki_copy_title), icon = { Icon(MenuSymbols.Copy, null, tint = TsuzukiTheme.colors.text) }) { context.copyToClipboard(manga.title, manga.title) },
                    ContextMenuAction(stringResource(MR.strings.tsuzuki_search_library), icon = { Icon(MenuSymbols.LibraryBooks, null, tint = TsuzukiTheme.colors.text) }) { librarySearch(manga.title) },
                    ContextMenuAction(stringResource(MR.strings.tsuzuki_search_all_sources), icon = { Icon(MenuSymbols.Globe, null, tint = TsuzukiTheme.colors.text) }) { doSearch(manga.title, true) },
                ),
                onClick = { titleExpanded = !titleExpanded },
            ) {
                TsuzukiText(
                    manga.title,
                    style = fittingTitle(manga.title, wordsWidth),
                    maxLines = if (titleExpanded) Int.MAX_VALUE else TitleLines + 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = LocalHeroTitleAnchor.current?.title() ?: Modifier,
                )
            }
            val author = manga.author?.takeIf { it.isNotBlank() }
            val artist = manga.artist?.takeIf { it.isNotBlank() && it != manga.author }
            if (author != null || artist != null) {
                Byline(
                    author = author?.let(::titleCaseAllCapsWords),
                    artist = artist?.let(::titleCaseAllCapsWords),
                    onBrowse = { doSearch(it, true) },
                    onCopy = { context.copyToClipboard(it, it) },
                    color = TsuzukiTheme.colors.text,
                )
            }
            // The list below counts the chapters and dates them, so neither is said here.
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                mangaStatusRes(manga)?.let {
                    TsuzukiText(stringResource(it), style = TsuzukiTheme.typography.subhead, color = TsuzukiTheme.colors.secondary, maxLines = 1)
                }
                if (showMangaDexRating) RatingFact(manga.id, onRatingClick)
                if (isSourceIncognito) TsuzukiText(stringResource(MR.strings.pref_incognito_mode), style = TsuzukiTheme.typography.subhead, color = TsuzukiTheme.colors.secondary)
                SourceLine(sourceFact(sourceName, mergedSourceCount, isStubSource), onSourceClick, wordsWidth.takeIf { fitsWide() })
            }
        }
        }
    }
}

/** The facts, the story under them with as many lines as the cover is high, and the actions at its foot. */
@Composable
private fun WordsBesideCover(
    coverHeight: Dp,
    story: (@Composable () -> Unit)?,
    foot: (@Composable () -> Unit)?,
    modifier: Modifier,
    facts: @Composable () -> Unit,
) {
    val gap = 16.dp
    // Beside a large cover a short story would leave a hole over the actions: the words end with the cover, as in two panes.
    val atFoot = fitsWide()
    // A low cover still leaves the story this much.
    val leastStory = with(LocalDensity.current) { TsuzukiTheme.typography.callout.lineHeight.toDp() } * 6
    Layout(listOf(facts, story ?: {}, foot ?: {}), modifier) { (facts, story, foot), constraints ->
        val wide = constraints.copy(minHeight = 0)
        val top = facts.map { it.measure(wide) }
        val end = foot.map { it.measure(wide) }
        val between = gap.roundToPx()
        val used = top.sumOf { it.height } + end.sumOf { it.height + between }
        val room = coverHeight.roundToPx() - used - between
        val middle = story.map { it.measure(wide.copy(maxHeight = maxOf(room, leastStory.roundToPx()))) }
        val height = maxOf(used + middle.sumOf { it.height + between }, coverHeight.roundToPx(), constraints.minHeight)
        layout(constraints.maxWidth, height) {
            var y = if (atFoot) height - used - middle.sumOf { it.height + between } else 0
            top.forEach { it.placeRelative(0, y); y += it.height }
            middle.forEach { it.placeRelative(0, y + between); y += between + it.height }
            y = height - end.sumOf { it.height }
            end.forEach { it.placeRelative(0, y); y += it.height }
        }
    }
}

/** The largest title size at which the longest word stays whole and the title fits [TitleLines] lines. */
@Composable
internal fun fittingTitle(title: String, width: Dp): TextStyle {
    val type = TsuzukiTheme.typography
    val measurer = rememberTextMeasurer()
    val room = with(LocalDensity.current) { width.toPx() }
    val density = LocalDensity.current
    return remember(title, room, density, type) {
        val longest = title.split(' ', '\u3000').maxByOrNull { it.length }.orEmpty()
        val steps = listOf(type.title1, type.title2, type.title3, type.headline)
        steps.firstOrNull {
            measurer.measure(longest, it, softWrap = false, maxLines = 1).size.width <= room &&
                measurer.measure(title, it, constraints = Constraints(maxWidth = room.toInt().coerceAtLeast(1))).lineCount <= TitleLines
        } ?: steps.last()
    }
}

private const val TitleLines = 5

/** The first of [steps] at which [text] is one line in [room], or the first of all where none is. */
@Composable
private fun oneLineStyle(text: String, room: Dp, steps: List<TextStyle>): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, room, density, steps) {
        val width = with(density) { room.toPx() }
        steps.firstOrNull { measurer.measure(text, it, softWrap = false, maxLines = 1).size.width <= width } ?: steps.first()
    }
}

internal fun mangaStatusRes(manga: Manga) = when (manga.status.toInt()) {
    SManga.ONGOING -> MR.strings.ongoing
    SManga.COMPLETED -> MR.strings.completed
    SManga.LICENSED -> MR.strings.licensed
    SManga.PUBLISHING_FINISHED -> MR.strings.publishing_finished
    SManga.CANCELLED -> MR.strings.cancelled
    SManga.ON_HIATUS -> MR.strings.on_hiatus
    else -> null
}

@Composable
private fun mangaStatusColor(status: StringResource?): Color {
    val colors = TsuzukiTheme.colors
    return when (status) {
        MR.strings.completed, MR.strings.licensed, MR.strings.publishing_finished -> colors.success
        MR.strings.ongoing -> colors.accent
        else -> colors.secondary
    }
}

@Composable
private fun sourceLineLabel(
    sourceName: String,
    sourceLanguage: String,
    mergedSourceCount: Int,
    isStubSource: Boolean,
): String = when {
    mergedSourceCount > 1 -> pluralStringResource(MR.plurals.tsuzuki_merged_from_sources, mergedSourceCount, mergedSourceCount)
    else -> listOfNotNull(sourceName.takeIf { it.isNotBlank() }, sourceLanguage.takeIf { it.isNotBlank() }).joinToString(" · ")
} + if (isStubSource) " · " + stringResource(MR.strings.tsuzuki_unavailable) else ""

/**
 * N12: the chapter-count segment of a metadata line. Known → the count; unknown → its slot is
 * reserved with a quiet skeleton so nothing reflows and no placeholder label ever swaps.
 */
@Composable
private fun ChapterCountText(chapterCount: Int?) {
    ChapterCountSlot(known = chapterCount != null, skeletonWidth = 72.dp, skeletonHeight = 12.dp) {
        if (chapterCount != null) {
            TsuzukiText(
                pluralStringResource(MR.plurals.manga_num_chapters, chapterCount, chapterCount),
                style = TsuzukiTheme.typography.subhead,
                color = TsuzukiTheme.colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * DET-12: the chapter count and its loading skeleton cross-fade inside a slot reserved at the
 * skeleton's size, so the count arriving neither pops in nor re-centres the line it sits in.
 */
@Composable
internal fun ChapterCountSlot(
    known: Boolean,
    skeletonWidth: Dp,
    skeletonHeight: Dp,
    content: @Composable () -> Unit,
) {
    Box(Modifier.widthIn(min = skeletonWidth), contentAlignment = Alignment.CenterStart) {
        Crossfade(
            targetState = known,
            animationSpec = if (TsuzukiTheme.motion.reduced) {
                androidx.compose.animation.core.snap()
            } else {
                androidx.compose.animation.core.tween(M3Motion.Short3)
            },
            label = "chapterCount",
        ) { show ->
            if (show) {
                content()
            } else {
                dev.errnolink.tsuzuki.designsystem.Skeleton(Modifier.size(skeletonWidth, skeletonHeight))
            }
        }
    }
}
@Composable
fun MangaInfoHeaderApple(
    appBarPadding: Dp,
    manga: Manga,
    accent: Color?,
    sourceName: String,
    sourceLanguage: String,
    isStubSource: Boolean,
    isSourceIncognito: Boolean,
    onCoverClick: () -> Unit,
    doSearch: (query: String, global: Boolean) -> Unit,
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    coverRatio: MutableFloatState,
    onCoverLoaded: () -> Unit,
    chapterCount: Int?,
    mergedSourceCount: Int = 0,
    actionRow: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = TsuzukiTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(top = appBarPadding + 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(TsuzukiTheme.spacing.small),
    ) {
        val knownRatio = remember(manga.id) { knownCoverRatio(manga.id) }
        var ratio by remember(manga.id) { mutableFloatStateOf(detailsCoverRatio(knownRatio)) }
        DetailsCoverSlot(centered = true, ratio = ratio, modifier = Modifier.padding(horizontal = TsuzukiTheme.spacing.gutter)) { slot ->
            DetailsCover(
                cover = manga.asMangaCover(),
                title = manga.title,
                ratio = ratio,
                onClick = onCoverClick,
                modifier = slot,
                onCoverDecoded = { height, width ->
                    coverRatio.floatValue = height.toFloat() / width
                    if (knownRatio == null) ratio = detailsCoverRatio(width.toFloat() / height)
                },
                onLoaded = onCoverLoaded,
            )
        }
        var titleExpanded by rememberSaveable(manga.id) { mutableStateOf(false) }
        ContextMenu(
            manga.title,
            listOf(
                ContextMenuAction(stringResource(MR.strings.tsuzuki_copy_title), icon = { Icon(MenuSymbols.Copy, null, tint = colors.text) }) { context.copyToClipboard(manga.title, manga.title) },
                ContextMenuAction(stringResource(MR.strings.tsuzuki_search_library), icon = { Icon(MenuSymbols.LibraryBooks, null, tint = colors.text) }) { librarySearch(manga.title) },
                ContextMenuAction(stringResource(MR.strings.tsuzuki_search_all_sources), icon = { Icon(MenuSymbols.Globe, null, tint = colors.text) }) { doSearch(manga.title, true) },
            ),
            modifier = Modifier.padding(horizontal = TsuzukiTheme.spacing.gutter),
            onClick = { titleExpanded = !titleExpanded },
        ) {
            TsuzukiText(
                manga.title,
                style = TsuzukiTheme.typography.title2.copy(textAlign = TextAlign.Center),
                maxLines = if (titleExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = LocalHeroTitleAnchor.current?.title() ?: Modifier,
            )
        }
        val author = manga.author?.takeIf { it.isNotBlank() }
        val artist = manga.artist?.takeIf { it.isNotBlank() && it != manga.author }
        if (author != null || artist != null) {
            Byline(
                author = author?.let(::titleCaseAllCapsWords),
                artist = artist?.let(::titleCaseAllCapsWords),
                onBrowse = { doSearch(it, true) },
                onCopy = { context.copyToClipboard(it, it) },
                color = ContinueActionColor.readableOn(accent ?: colors.accent, colors.background),
                modifier = Modifier.padding(horizontal = TsuzukiTheme.spacing.gutter),
            )
        }
        val statusRes = mangaStatusRes(manga)
        AppleMetaLine(
            statusText = statusRes?.let { stringResource(it) },
            statusColor = mangaStatusColor(statusRes),
            chapterCount = chapterCount,
            sourceLabel = sourceLineLabel(sourceName, sourceLanguage, mergedSourceCount, isStubSource),
            onSourceClick = onSourceClick,
            modifier = Modifier.padding(horizontal = TsuzukiTheme.spacing.gutter),
        )
        if (isSourceIncognito) {
            TsuzukiText(
                stringResource(MR.strings.pref_incognito_mode),
                modifier = Modifier.padding(horizontal = TsuzukiTheme.spacing.gutter),
                style = TsuzukiTheme.typography.caption1,
                color = colors.secondary,
            )
        }
        actionRow()
    }
}

@Composable
private fun AppleMetaLine(
    statusText: String?,
    statusColor: Color,
    chapterCount: Int?,
    sourceLabel: String,
    onSourceClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TsuzukiTheme.colors
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TsuzukiTheme.spacing.tiny),
    ) {
        var emitted = false
        statusText?.let {
            TsuzukiText(it, style = TsuzukiTheme.typography.subhead, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            emitted = true
        }
        // N12: the count's slot is always present (skeleton until known) so the line never reflows
        // and no `Chapters` placeholder swaps for `31 chapters` after arrival.
        if (emitted) TsuzukiText("·", style = TsuzukiTheme.typography.subhead, color = colors.secondary)
        ChapterCountText(chapterCount)
        TsuzukiText("·", style = TsuzukiTheme.typography.subhead, color = colors.secondary)
        Row(
            Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onSourceClick),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TsuzukiText(
                sourceLabel,
                modifier = Modifier.weight(1f, fill = false),
                style = TsuzukiTheme.typography.subhead,
                color = colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(TsuzukiIcons.ChevronRight, null, Modifier.size(12.dp), tint = colors.secondary)
        }
    }
}

/** Cleans display names: whitespace words written fully in caps (length > 1, leading letter) become Title Case; order untouched. */
internal fun titleCaseAllCapsWords(name: String): String =
    name.split(' ').joinToString(" ") { word ->
        if (word.length > 1 && word.firstOrNull()?.isLetter() == true && word == word.uppercase(Locale.ROOT)) {
            word.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) }
        } else {
            word
        }
    }

@Composable
private fun SourceLine(label: String, onClick: () -> Unit, room: Dp? = null) {
    val colors = TsuzukiTheme.colors
    // Beside a cover on a wide page the pane is narrow and often low as well: a smaller size keeps the line one line.
    val type = TsuzukiTheme.typography
    val style = if (room == null) type.subhead else oneLineStyle(label, room - 16.dp, listOf(type.subhead, type.footnote, type.caption1))
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TsuzukiText(
            label,
            Modifier.weight(1f, fill = false),
            style = style,
            color = colors.secondary,
            // Beside a cover the column is narrow, and there is height to spare.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(TsuzukiIcons.ChevronRight, null, Modifier.size(14.dp), tint = colors.secondary)
    }
}

@Composable
private fun Byline(
    author: String?,
    artist: String?,
    onBrowse: (String) -> Unit,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = TsuzukiTheme.colors.secondary,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = listOfNotNull(author, artist).joinToString(" · ")
    Box(modifier) {
        TsuzukiText(
            label,
            Modifier
                .clickable { expanded = true }
                .padding(vertical = 2.dp),
            style = TsuzukiTheme.typography.subhead,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        GlassMenu(
            expanded,
            label,
            buildList {
                author?.let {
                    add(ContextMenuAction(stringResource(MR.strings.tsuzuki_browse_author), icon = { Icon(MaterialSymbols.Search, null, tint = TsuzukiTheme.colors.text) }) { onBrowse(it) })
                }
                artist?.let {
                    add(ContextMenuAction(stringResource(MR.strings.tsuzuki_browse_artist), icon = { Icon(MaterialSymbols.Search, null, tint = TsuzukiTheme.colors.text) }) { onBrowse(it) })
                }
                add(ContextMenuAction(stringResource(MR.strings.tsuzuki_copy_name), icon = { Icon(MenuSymbols.Copy, null, tint = TsuzukiTheme.colors.text) }) { onCopy(label) })
            },
            onDismissRequest = { expanded = false },
        )
    }
}

/** "MangaDex +1": where the chapters come from, and how many other places. */
@Composable
private fun sourceFact(sourceName: String, mergedSourceCount: Int, isStubSource: Boolean): String {
    val first = sourceName.substringBefore(',').trim().replace(BracketedFlag, "")
    return when {
        isStubSource -> stringResource(MR.strings.tsuzuki_unavailable)
        mergedSourceCount > 1 -> "$first +${mergedSourceCount - 1}"
        // The language never stands on a line of its own.
        first.endsWith(')') && ' ' in first -> first.substringBeforeLast(' ') + "\u00A0" + first.substringAfterLast(' ')
        else -> first
    }
}

/** The flag a source's name ends with in lists of several languages; on its own title page it says nothing. */
private val BracketedFlag = Regex("""\s*\([^\p{L}\p{N}]+\)$""")

/** "9.55 from 143K": the rating and how many follow the title, once they are known. */
@Composable
private fun RatingFact(mangaId: Long, onClick: () -> Unit) {
    val stats = rememberMangaDexHeroStats(mangaId = mangaId)
    val rating = stats?.rating?.let { String.format(java.util.Locale.getDefault(), "%.2f", it) }
    val follows = stats?.follows?.let(::formatFollowsCompact)
    TsuzukiText(
        when {
            rating != null && follows != null -> stringResource(MR.strings.tsuzuki_rating_from, rating, follows)
            follows != null -> stringResource(MR.strings.tsuzuki_follows, follows)
            else -> rating ?: " "
        },
        Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = stats != null, onClick = onClick),
        style = TsuzukiTheme.typography.subhead,
        color = TsuzukiTheme.colors.secondary,
        maxLines = 1,
    )
}

internal fun formatFollowsCompact(follows: Long): String = when {
    follows >= 1_000_000 -> {
        // C-follows: millions are divided by a million — the old 100_000f printed 1 234 567
        // follows as "12.3M".
        val millions = follows / 1_000_000f
        if (millions % 1f == 0f) "${millions.toInt()}M" else String.format(java.util.Locale.getDefault(), "%.1fM", millions)
    }
    follows >= 1_000 -> "${follows / 1_000}K"
    else -> follows.toString()
}

@Composable
private fun DetailsCover(
    cover: tachiyomi.domain.manga.model.MangaCover,
    title: String,
    ratio: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCoverDecoded: (height: Int, width: Int) -> Unit,
    onLoaded: () -> Unit = {},
) {
    val key = "${cover.sourceId}:${cover.mangaId}:${cover.url}:${cover.lastModified}"
    val arrivals = LocalShellArrivals.current ?: rememberCoverArrivalState()
    val isMdCover = remember(cover.url) { cover.url?.let { exh.md.utils.MdCoverVariantUtil.isMangaDexCover(it) } == true }
    val hasCustomCover = remember(cover.mangaId, cover.lastModified) { Injekt.get<CoverCache>().getCustomCoverFile(cover.mangaId).exists() }
    val smallVariantUrl = remember(cover.url, isMdCover) {
        if (isMdCover) cover.url?.let { exh.md.utils.MdCoverVariantUtil.getVariantUrl(it, exh.md.utils.MangaDexCoverVariant.MEDIUM) } else null
    }
    var originalLoaded by remember(key) { mutableStateOf(false) }
    var smallLoaded by remember(key) { mutableStateOf(false) }
    var originalCached by remember(key) { mutableStateOf(false) }
    var smallCached by remember(key) { mutableStateOf(false) }
    var failed by remember(key) { mutableStateOf(false) }
    var retryAttempt by remember(key) { mutableIntStateOf(0) }
    val retry: () -> Unit = {
        cover.url?.let(dev.errnolink.tsuzuki.network.RefusedCovers.shared::forget)
        retryAttempt++
    }
    val context = LocalContext.current
    val sizeResolver = rememberConstraintsSizeResolver()
    val originalRequest = remember(cover, context, sizeResolver, retryAttempt) {
        ImageRequest.Builder(context)
            .data(cover)
            .size(sizeResolver)
            .precision(Precision.INEXACT)
            .crossfade(false)
            .build()
    }
    val linkCover = dev.errnolink.tsuzuki.ui.linkcard.LocalLinkCover.current
    val placeholderRequest = remember(smallVariantUrl, context, linkCover) {
        if (linkCover != null) null else smallVariantUrl?.let {
            ImageRequest.Builder(context)
                .data(it)
                .precision(Precision.INEXACT)
                .crossfade(false)
                .build()
        }
    }
    val motion = TsuzukiTheme.motion
    val alpha by animateFloatAsState(
        targetValue = if (originalLoaded) 1f else 0f,
        animationSpec = if (motion.reduced) snap() else tween(durationMillis = 300),
        label = "details_cover_crossfade",
    )
    val heroBitmap = linkCover ?: remember(cover.mangaId) { dev.errnolink.tsuzuki.ui.motion.MangaHero.source(cover.mangaId)?.image }
    Box(
        modifier
            .readerFallbackOrigin()
            .mangaHeroTarget(cover.mangaId)
            .coverOrigin(cover.mangaId)
            .shadow(6.dp, coverShape()),
    ) {
        CoverImage(
            imageKey = key,
            aspectRatio = ratio,
            loaded = smallLoaded || originalLoaded || heroBitmap != null,
            arrivals = arrivals,
            cached = originalCached || smallCached || heroBitmap != null,
            label = title,
            onClick = if (failed && !smallLoaded && heroBitmap == null) retry else onClick,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (heroBitmap != null && (!originalLoaded || alpha < 1f)) {
                androidx.compose.foundation.Image(
                    bitmap = heroBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            if (isMdCover && !hasCustomCover && placeholderRequest != null && (!originalLoaded || alpha < 1f)) {
                AsyncImage(
                    model = placeholderRequest,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onSuccess = {
                        smallCached = it.result.dataSource == DataSource.MEMORY_CACHE
                        smallLoaded = true
                    },
                )
            }
            AsyncImage(
                model = originalRequest,
                contentDescription = stringResource(MR.strings.manga_cover),
                modifier = Modifier.fillMaxSize().alpha(if (smallLoaded || heroBitmap != null) alpha else 1f).then(sizeResolver),
                contentScale = ContentScale.Crop,
                onSuccess = {
                    val image = it.result.image
                    if (image.width > 0 && image.height > 0) {
                        onCoverDecoded(image.height, image.width)
                    }
                    originalCached = it.result.dataSource == DataSource.MEMORY_CACHE
                    originalLoaded = true
                    onLoaded()
                    failed = false
                },
                onError = { failed = true },
            )
        }
        if (failed && !smallLoaded && heroBitmap == null) {
            Column(
                Modifier.align(Alignment.Center).clickable(onClick = retry).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(TsuzukiIcons.RefreshCw, stringResource(MR.strings.tsuzuki_retry_cover), Modifier.size(24.dp), tint = TsuzukiTheme.colors.secondary)
                TsuzukiText(stringResource(MR.strings.tsuzuki_cover_unavailable_retry), style = TsuzukiTheme.typography.caption1, color = TsuzukiTheme.colors.secondary)
            }
        }
    }
}

@Composable
internal fun TagChip(
    label: String,
    query: String,
    onSearch: (String) -> Unit,
    onCopy: (String) -> Unit,
    onGlobalSearch: (String, Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = TsuzukiTheme.colors
    Box {
        TsuzukiText(
            label,
            Modifier.clip(RoundedCornerShape(10.dp)).background(colors.elevated)
                .clickable { expanded = true }.padding(vertical = 7.dp, horizontal = 10.dp),
            style = TsuzukiTheme.typography.footnote,
            color = colors.secondary,
        )
        GlassMenu(
            expanded,
            label,
            listOf(
                ContextMenuAction(stringResource(MR.strings.tsuzuki_search_this_source), icon = { Icon(MaterialSymbols.Search, null, tint = colors.text) }) { onSearch(query) },
                ContextMenuAction(stringResource(MR.strings.tsuzuki_search_all_sources), icon = { Icon(MenuSymbols.Globe, null, tint = colors.text) }) { onGlobalSearch(query, true) },
                ContextMenuAction(stringResource(MR.strings.tsuzuki_copy_tag), icon = { Icon(MenuSymbols.Copy, null, tint = colors.text) }) { onCopy(query) },
            ),
            onDismissRequest = { expanded = false },
        )
    }
}
