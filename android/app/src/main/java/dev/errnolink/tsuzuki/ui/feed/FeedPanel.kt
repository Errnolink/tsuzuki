package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.Play
import dev.errnolink.tsuzuki.designsystem.SegmentGap
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.selectionFill
import androidx.compose.ui.semantics.selected
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.chase
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.ui.details.ChapterDownloadIndicator
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.details.numberedTitle
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.data.download.model.Download as ChapterDownload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** The title a panel shows, under the [key] it has in its day. */
internal class PanelTitle(val key: String, val group: FeedTitleGroup)

/**
 * The room under one row of covers, where the chapters of an open title drop out. Its [height] is the
 * only thing that is animated in layout; everything inside reads it and only moves or fades.
 */
@Stable
internal class FeedPanelState(open: Boolean) {
    var open by mutableStateOf(open)
        private set
    var title by mutableStateOf<PanelTitle?>(null)
        private set

    /** The title that is making way for [title]. */
    var leaving by mutableStateOf<PanelTitle?>(null)
        private set

    /** The height of one of its chapters. */
    var row = 0

    /** What the shown title needs; known from its first layout. */
    var needs by mutableIntStateOf(0)
    val height = Animatable(0f)

    /** A panel that is open when it appears, after a turn of the screen or a scroll, does not open again. */
    var stands by mutableStateOf(open)
        private set

    private var swaps by mutableIntStateOf(0)
    private var swapsRun by mutableIntStateOf(0)
    private var swapFrom by mutableFloatStateOf(0f)
    private val swap = Animatable(1f)

    /** How far [title] has taken the place of [leaving]. */
    fun swapped(): Float = if (swapsRun == swaps) swap.value else swapFrom

    /** The one title that can be used: not one that leaves, nor one that does not show yet. */
    fun live(key: String): Boolean = open && title?.key == key && (leaving == null || swapped() >= 0.5f)

    fun shown(): Float = if (stands) needs.toFloat() else height.value

    /** Called while composing, so it must not subscribe the caller to what it looks at. */
    fun show(next: PanelTitle?) = Snapshot.withoutReadObservation {
        open = next != null
        if (next != null && (title?.key != next.key || title?.group !== next.group)) put(next)
    }

    private fun put(next: PanelTitle) {
        val now = title
        if (now != null && now.key != next.key && shown() > 0f) {
            // It goes on from what shows at this moment: back to the one that is still leaving, or on to a third.
            val here = swapped()
            val old = leaving
            if (old != null && old.key != next.key && here < 0.5f) {
                swapFrom = here
            } else {
                swapFrom = 1f - here
                leaving = now
            }
            swaps++
        }
        title = next
    }

    suspend fun run(reduced: Boolean) {
        if (stands) {
            height.snapTo(snapshotFlow { needs }.first { it > 0 }.toFloat())
            stands = false
        }
        height.chase({ to -> KasaneSprings.day(opening = to > 0f, reduced) }) { if (open) needs.toFloat() else 0f }
    }

    suspend fun runSwap(reduced: Boolean) = snapshotFlow { swaps }.collectLatest { count ->
        if (count == swapsRun) return@collectLatest
        swap.snapTo(swapFrom)
        swapsRun = count
        swap.animateTo(1f, if (reduced) snap() else tween(M3Motion.Calm.DaySwap, easing = M3Motion.Standard))
        if (swaps == count) leaving = null
    }

    /** Closed for good: nothing is left to draw. */
    suspend fun runEnd() = snapshotFlow { !open && !stands && height.value <= 0f }.collect { gone ->
        if (gone) {
            title = null
            leaving = null
        }
    }
}

/** How much of a part that starts at [top] shows while the panel is [shown] high: it comes in as the edge passes it. */
internal fun partShown(shown: Float, top: Int, height: Int): Float =
    ((shown - top - 0.25f * height) / (0.7f * height).coerceAtLeast(1f)).coerceIn(0f, 1f)

/** Nothing of the panel shows below its edge. */
private fun Modifier.panelEdge(shown: () -> Float): Modifier = drawWithContent {
    val bottom = shown()
    if (bottom > 1f) clipRect(bottom = bottom) { this@drawWithContent.drawContent() }
}

/** The panel under one row of covers. It has no ground of its own: what is in it stands on the page. */
@Composable
internal fun FeedPanel(
    state: FeedPanelState,
    modifier: Modifier = Modifier,
    /** The flag is false for a title that may not be used now. */
    body: @Composable (PanelTitle, live: () -> Boolean) -> Unit,
) {
    val reduced = TsuzukiTheme.motion.reduced
    LaunchedEffect(state, reduced) { state.run(reduced) }
    LaunchedEffect(state, reduced) { state.runSwap(reduced) }
    LaunchedEffect(state) { state.runEnd() }
    val title = state.title ?: return
    Layout(
        modifier = modifier.panelEdge(state::shown),
        content = {
            listOfNotNull(state.leaving?.takeIf { it.key != title.key }, title).forEach { shown ->
                key(shown.key) {
                    val live = remember { derivedStateOf { state.live(shown.key) } }
                    PanelParts(state::shown, if (live.value) Modifier else Modifier.clearAndSetSemantics {}) { body(shown, live::value) }
                }
            }
        },
    ) { measurables, constraints ->
        val parts = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        val needs = parts.last().height
        if (state.needs != needs) state.needs = needs
        layout(constraints.maxWidth, state.shown().toInt()) {
            parts.forEachIndexed { index, part ->
                val stays = index == parts.lastIndex
                part.placeRelativeWithLayer(0, 0) {
                    val swapped = state.swapped()
                    val here = if (stays) (swapped * 2f - 1f) else (1f - swapped * 2f)
                    alpha = if (stays && swapped >= 1f) 1f else here.coerceIn(0f, 1f)
                }
            }
        }
    }
}

/** The parts of a title one under the other. Each comes in as the edge of the panel passes it, and leaves the same way. */
@Composable
private fun PanelParts(shown: () -> Float, modifier: Modifier, content: @Composable () -> Unit) {
    val rise = with(LocalDensity.current) { 14.dp.toPx() }
    Layout(content, modifier) { measurables, constraints ->
        val inside = Constraints(maxWidth = constraints.maxWidth)
        val parts = measurables.map { it.measure(inside) }
        val first = PanelTop.roundToPx()
        layout(constraints.maxWidth, first + parts.sumOf { it.height } + PanelBottom.roundToPx()) {
            var y = first
            parts.forEach { part ->
                val top = y
                part.placeRelativeWithLayer(0, top) {
                    val here = partShown(shown(), top, part.height)
                    alpha = here
                    translationY = (here - 1f) * rise
                }
                y += part.height
            }
        }
    }
}

/**
 * What was found behind an open title, as an answer to [question]. A changed title or a return to the
 * page asks anew, and until then an old answer opens nothing and claims nothing.
 */
@Immutable
private class PanelAnswer(val question: Any, val downloads: FeedDownloads?, val complete: Boolean, val found: Boolean)

/** What to do with an open title, and its chapters as the rows of one group. */
@Composable
internal fun FeedPanelBody(
    title: PanelTitle,
    limit: Int,
    /** Counts the returns to this page: something may have been read or saved in between. */
    returns: Int,
    /** Whether chapters are being chosen, the chosen items by id, and what takes or leaves one. */
    choosing: Boolean = false,
    chosen: Set<String> = emptySet(),
    change: (List<FeedChapterItem>) -> Unit = {},
    model: UnifiedFeedScreenModel,
    more: () -> Unit,
    live: () -> Boolean,
    /** Told how high a chapter is. */
    rowHeight: (Int) -> Unit,
) {
    val group = title.group
    val colors = TsuzukiTheme.colors
    var answer by remember { mutableStateOf<PanelAnswer?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    val question = remember(group, returns, tries) { Any() }
    LaunchedEffect(question) {
        answer = try {
            val found = model.resolveUpdates(group)
            PanelAnswer(question, found, complete = found?.chapters?.size == group.chapters.size, found = found != null)
        } catch (e: java.io.IOException) {
            PanelAnswer(question, answer?.downloads, complete = false, found = false)
        }
    }
    val resolved = answer?.downloads
    val current = answer?.takeIf { it.question === question }
    // A look that is over at once must not flicker, so the buttons change only for one that takes longer.
    var waited by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(question) {
        delay(LookMillis)
        waited = question
    }
    val shown = current ?: answer?.takeIf { waited !== question }
    val available = resolved?.availability?.collectAsState(initial = null)?.value
    val chapters = remember(group) { group.chapters.asReversed() }
    var list by rememberSaveable { mutableStateOf(false) }
    val next = resolved?.next
    // Only the answer to this very question may open a chapter: the newest of today is not the next one to read.
    ReadButton(next, chapters, enabled = !choosing && shown?.found == true && next != null) {
        if (current?.found == true && next != null && live()) model.readChapter(next)
    }
    val row: @Composable (FeedChapterItem, first: Boolean, last: Boolean, () -> Boolean) -> Unit = { chapter, first, last, usable ->
            PanelChapter(
            chapter, resolved, available, { if (usable()) model.openChapter(group, chapter) }, { if (usable()) change(listOf(chapter)) }, usable,
            choosing, chapter.id in chosen,
            groupRowShape(first, last),
        )
    }
    val again = current != null && !current.complete
    val hidden = chapters.size > limit
    chapters.take(limit).forEachIndexed { index, chapter ->
        key(chapter.id) {
            Box(Modifier.padding(top = if (index == 0) 4.dp else 0.dp).onSizeChanged { if (index == 1) rowHeight(it.height) }) {
                row(chapter, index == 0, index == minOf(limit, chapters.size) - 1 && !again && !hidden, live)
            }
        }
    }
    if (again) GroupLink(stringResource(MR.strings.action_retry), last = !hidden, enabled = !choosing) { if (live()) tries++ }
    if (hidden) GroupLink(stringResource(MR.strings.tsuzuki_feed_show_all, chapters.size), last = true, enabled = !choosing) {
        if (live()) { if (chapters.size > PanelChapters) list = true else more() }
    }
    // A batch this long would be one endless item of the page.
    if (list) DetentSheet(true, group.mangaTitle, { list = false }, scrollContent = false, kind = SheetKind.Free) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp), flingBehavior = tsuzukiFlingBehavior()) {
            itemsIndexed(chapters, key = { _, chapter -> chapter.id }) { index, chapter -> row(chapter, index == 0, index == chapters.lastIndex) { !choosing } }
        }
    }
}

/** A row of the group that leads somewhere else. */
@Composable
private fun GroupLink(text: String, last: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(groupRowShape(first = false, last = last)).background(TsuzukiTheme.colors.grouped)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp + if (last) 0.dp else SegmentGap).padding(horizontal = RowSide, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiText(text, style = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.Medium), color = TsuzukiTheme.colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** On a wide window the pill is as wide as its words, at the start of the group, and never longer than this. */
private val WideReadButton = 360.dp

/** A pill as wide as the group under it, on a wide window no longer than its words. It is a little lower than what can be touched. */
@Composable
private fun ReadButton(next: Chapter?, chapters: List<FeedChapterItem>, enabled: Boolean, onClick: () -> Unit) {
    // A pill across a whole tablet is far too big a button for one chapter.
    val wide = fitsWide()
    val breadth = if (wide) Modifier.widthIn(max = WideReadButton) else Modifier.fillMaxWidth()
    val colors = TsuzukiTheme.colors
    val number = next?.chapterNumber?.takeIf { it >= 0 }
    val verb = if (number == null) MR.strings.tsuzuki_read else feedReadAction(number, chapters)
    val label = when {
        number == null -> stringResource(MR.strings.tsuzuki_read)
        verb == MR.strings.tsuzuki_continue -> stringResource(MR.strings.tsuzuki_feed_continue_n, formatChapterNumber(number))
        else -> stringResource(MR.strings.tsuzuki_feed_read_n, formatChapterNumber(number))
    }
    val spoken = listOfNotNull(
        stringResource(verb),
        number?.let { stringResource(MR.strings.tsuzuki_chapter_n, formatChapterNumber(it)) },
    ).joinToString(", ")
    val height = if (LocalDensity.current.fontScale > 1.2f) 52.dp else 44.dp
    val touch = remember { MutableInteractionSource() }
    val ink = if (enabled) colors.onAccent else colors.secondary
    Box(
        Modifier.then(breadth).heightIn(min = 48.dp).clickable(touch, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken },
        contentAlignment = if (wide) Alignment.CenterStart else Alignment.Center,
    ) {
        Row(
            Modifier.then(breadth).height(height).clip(CircleShape).background(if (enabled) colors.accent else colors.selectedFill.copy(alpha = 0.45f))
                .indication(touch, LocalIndication.current)
                .padding(horizontal = RowSide),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            Icon(TsuzukiIcons.Play, null, Modifier.size(20.dp), tint = ink)
            TsuzukiText(label, Modifier.clearAndSetSemantics {}, TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PanelChapter(
    item: FeedChapterItem,
    downloads: FeedDownloads?,
    available: FeedDownloads.Availability?,
    /** Opens the chapter, or chooses it. */
    open: () -> Unit,
    /** A hold: chooses the chapter, which starts choosing. */
    hold: () -> Unit,
    usable: () -> Boolean,
    choosing: Boolean,
    chosen: Boolean,
    shape: Shape,
) {
    val colors = TsuzukiTheme.colors
    val chapter = downloads?.chapter(item)
    val queued = chapter?.let { available?.queued?.get(it.id) }
    val status = queued?.statusFlow?.collectAsState()?.value
        ?: if (chapter != null && available?.saved?.contains(chapter.id) == true) ChapterDownload.State.DOWNLOADED else ChapterDownload.State.NOT_DOWNLOADED
    val progress = queued?.progressFlow?.collectAsState(initial = queued.progress)
    // The item follows the database; the stored chapter is as old as the last look at it and only knows more about a follow.
    val read = if (item.chapterId != null) item.isRead else chapter?.read ?: item.isRead
    val bookmarked = chapter?.bookmark == true
    // One value for the mark and the words, so they change as one.
    val seen = animateFloatAsState(if (read) 1f else 0f, if (TsuzukiTheme.motion.reduced) snap() else tween(ReadMillis, easing = M3Motion.Standard), label = "read")
    val numbered = remember(item) { ChapterLabel.splitNumber(item.chapterName, item.chapterNumber, false) }
    val states = listOfNotNull(
        stringResource(MR.strings.unread).takeIf { !read },
        stringResource(MR.strings.action_filter_bookmarked).takeIf { bookmarked },
    ).joinToString(", ")
    val select = stringResource(MR.strings.tsuzuki_select)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.grouped)
            .selectionFill(chosen)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = if (choosing) select else stringResource(MR.strings.tsuzuki_open_chapter),
                onLongClickLabel = select,
                onLongClick = hold,
                onClick = if (choosing) hold else open,
            )
            .semantics {
                if (choosing) selected = chosen
                if (states.isNotEmpty()) stateDescription = states
            }
            .heightIn(min = 48.dp + SegmentGap)
            .padding(start = RowSide, end = 8.dp, bottom = SegmentGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The mark of a chosen row stands where the unread dot is.
        Box(Modifier.size(if (choosing) 24.dp else 8.dp).drawBehind { if (!choosing) drawCircle(colors.accent, alpha = 1f - seen.value) }) {
            if (choosing) SelectionMark(selected = chosen, Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f).padding(vertical = 3.dp)) {
            BasicText(
                numberedTitle(numbered, stringResource(MR.strings.tsuzuki_ch_short)),
                style = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                color = { lerp(colors.text, colors.secondary, seen.value) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            item.scanlator?.takeIf { it.isNotBlank() }?.let {
                TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (bookmarked) Icon(TsuzukiIcons.Bookmark, null, Modifier.size(16.dp), tint = colors.accent)
        ChapterDownloadIndicator(
            enabled = available != null && chapter != null,
            downloadStateProvider = { status },
            downloadProgressProvider = { progress?.value ?: 0 },
            onClick = { action -> if (chapter != null && usable() && !choosing) downloads.act(chapter, action) },
            quiet = true,
        )
    }
}

/** One change for everything a tap recolours in the feed. */
internal const val ReadMillis = 180

/** Chapters in a panel when it opens, and the most it ever holds. More than that open in a list of their own. */
internal const val FirstChapters = 5
internal const val PanelChapters = 25

/** So few stay when the words are too large for [FirstChapters]. */
private const val LeastChapters = 2

/** How many of [shown] chapters may stay when the panel is [over] px too high for the page and one chapter takes [row]. */
internal fun fittingChapters(shown: Int, over: Int, row: Int): Int =
    if (over <= 0 || row <= 0) shown else (shown - (over + row - 1) / row).coerceAtLeast(minOf(LeastChapters, shown))

private const val LookMillis = 300L

private val PanelTop = 2.dp
private val PanelBottom = 6.dp

/** What the words stand off the start of a row, and a row that ends in one from the end. */
private val RowSide = 14.dp
