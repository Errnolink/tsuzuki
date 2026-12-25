package dev.errnolink.tsuzuki.ui.feed

import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import kotlin.math.ceil
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import eu.kanade.tachiyomi.ui.home.HomeScreen
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.errnolink.tsuzuki.designsystem.*
import dev.errnolink.tsuzuki.ui.shell.*
import dev.errnolink.tsuzuki.ui.states.FeedEmptyState
import java.time.LocalDate
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** The drawer lists updates in ascending order; unnumbered extras have no place on that scale. */
internal fun feedReadAction(number: Double, updates: List<FeedChapterItem>) =
    if (number < (updates.firstOrNull { it.chapterNumber >= 0 }?.chapterNumber ?: number)) {
        MR.strings.tsuzuki_continue
    } else {
        MR.strings.tsuzuki_read
    }

private val FeedEdge = 16.dp
private val RingSpace = 4.dp
private val RingWidth = 2.dp
private val CoverCorner = 10.dp

/** The open title and how many of its chapters show. */
internal data class DaySelection(val key: String? = null, val limit: Int = FirstChapters) {
    fun tap(target: String?) = DaySelection(target.takeUnless { it == key })

    fun more() = copy(limit = PanelChapters)

    companion object {
        val Saver = listSaver<DaySelection, Any?>({ listOf(it.key, it.limit) }, { DaySelection(it[0] as String?, it[1] as Int) })
    }
}

private val PanelWidth = 640.dp
private val CellGap = 4.dp

/** The least between the names of two days on one line. */
private val DayGap = 16.dp

/** Covers of about the library's size; on a low screen small enough that Read stands under an open one. */
internal fun wideFeedColumns(pageWidth: Dp, low: Boolean, fontScale: Float): Int =
    ((pageWidth - FeedEdge * 2) / ((if (low) 116.dp else 150.dp) * fontScale.coerceIn(1f, 1.3f))).toInt().coerceAtLeast(3)

/**
 * How far the page goes up so that a panel of [panel] px under a row that ends at [rowBottom] ends above [end].
 * The row stays in sight, unless that would leave no room for the [least] px with the buttons.
 */
internal fun panelScroll(rowTop: Int, rowBottom: Int, panel: Int, end: Int, least: Int = 0): Int =
    maxOf(minOf(rowBottom + panel - end, rowTop), rowBottom + minOf(least, panel) - end, 0)

/**
 * Where the chapters of an open title stand, with the page's edge around them, and how wide they are: a readable width
 * as close under the cover as the page allows, from the edge of one cover to the edge of another.
 */
internal fun panelPlace(column: Int, columns: Int, pageWidth: Dp): Pair<Dp, Dp> {
    val step = columnStep(columns, pageWidth)
    val covers = ceil((PanelWidth - FeedEdge * 2) / step).toInt().coerceIn(1, columns)
    // What would stay free beside it is too little to be anything but a hole.
    if (columns - covers < 2) return 0.dp to pageWidth
    val first = (column - (covers - 1) / 2).coerceIn(0, columns - covers)
    return step * first to step * covers - CellGap - RingSpace * 2 + FeedEdge * 2
}

/** What one line of covers holds of a [day], from [column] on. Only a day's first line says its name. */
internal class DayPart(val day: LocalDate, val named: Boolean, val column: Int, val groups: List<FeedTitleGroup>) {
    fun key(group: FeedTitleGroup) = "$day-${group.groupKey}"
}

/** One line of covers. Its [key] is that of its first cover, and [heading] that of the names over it. */
internal class DayLine(val parts: List<DayPart>) {
    val key = parts.first().let { it.key(it.groups.first()) }
    val heading = parts.firstOrNull { it.named }?.let { "heading-${it.day}" }
    val keys: List<String> get() = parts.flatMap { part -> part.groups.map(part::key) }
}

/**
 * The days along lines of [columns] covers. With [nameColumns], the columns a day's name takes, a day starts where the one
 * before it ends if it fits there whole; without it every day has lines of its own.
 */
internal fun dayLines(days: List<Pair<LocalDate, List<FeedTitleGroup>>>, columns: Int, nameColumns: ((LocalDate) -> Int)?): List<DayLine> {
    val lines = mutableListOf<MutableList<DayPart>>()
    var next = columns
    days.forEach { (day, groups) ->
        groups.chunked(columns).forEachIndexed { index, covers ->
            // A name that is longer than its covers keeps its room, or it would run into the next one.
            val room = if (index == 0 && nameColumns != null) maxOf(covers.size, nameColumns(day).coerceAtMost(columns)) else covers.size
            if (index == 0 && nameColumns != null && next + room <= columns) {
                lines.last() += DayPart(day, true, next, covers)
                next += room
            } else {
                lines += mutableListOf(DayPart(day, index == 0, 0, covers))
                next = room
            }
        }
    }
    return lines.map(::DayLine)
}

/** Where the item [key] stands in the list of [lines]: the name of a day, or the line with a cover. */
internal fun feedIndexOf(lines: List<DayLine>, key: String): Int? {
    var index = 0
    lines.forEach { line ->
        if (line.heading != null) {
            if (line.parts.any { it.named && "heading-${it.day}" == key }) return index
            index++
        }
        if (key in line.keys) return index
        index++
    }
    return null
}

/** From one column to the next. */
private fun columnStep(columns: Int, pageWidth: Dp): Dp = (pageWidth - (FeedEdge - RingSpace) * 2 + CellGap) / columns

@Composable
internal fun DayFeed(
    state: UnifiedFeedState,
    model: UnifiedFeedScreenModel,
    list: LazyListState,
    search: TopBarSearch,
    glass: GlassContext,
    toasts: ToastHostState,
    openTitle: (Long) -> Unit,
    history: () -> Unit,
    calendar: () -> Unit,
    markAll: () -> Unit,
    markDay: (LocalDate, List<FeedTitleGroup>) -> Unit,
) {
    val clock = localReadingDay()
    LaunchedEffect(clock.zone) { model.regroup() }
    var selection by rememberSaveable(stateSaver = DaySelection.Saver) { mutableStateOf(DaySelection()) }
    val selectedGroup = remember(state.dayGroups, selection.key) {
        selection.key?.let { key -> state.dayGroups.asSequence().mapNotNull { (day, groups) ->
            groups.find { "$day-${it.groupKey}" == key }
        }.firstOrNull() }
    }
    LaunchedEffect(selectedGroup, state.isLoading) { if (selectedGroup == null && !state.isLoading) selection = DaySelection() }
    // Choosing several chapters. A cover that is chosen stands for every chapter it shows; its rows are one chapter each.
    val chosen by model.chosen.collectAsState()
    val choosing = chosen.isNotEmpty()
    val stored by model.chosenChapters.collectAsState()
    val feedName = stringResource(MR.strings.tsuzuki_feed)
    val choice = if (choosing) feedSelection(model.chosenItems(), stored, feedUndoTitle(model.chosenItems(), feedName), model) else null
    var barHeight by remember { mutableStateOf(0.dp) }
    val front = LocalShellTopActive.current
    LaunchedEffect(choosing, front) {
        HomeScreen.showBottomNav(!choosing)
        // Another tab in front ends it, also while both are on the screen.
        if (!front && choosing) model.endChoosing()
    }
    // Leaving the page ends it.
    DisposableEffect(Unit) { onDispose { model.endChoosing() } }
    BackHandler(selectedGroup != null && !choosing) { selection = selection.tap(null) }
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    val wide = fitsWide()
    val pageWidth = tabPageWidth()
    val columns = if (wide) wideFeedColumns(pageWidth, isLowScreen(), LocalDensity.current.fontScale) else TsuzukiLayout.feedColumns
    val heading = stringResource(MR.strings.tsuzuki_feed)
    val under = remember(list) { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / 64f).coerceAtMost(1f) } }
    val pull = LocalPullPanel.current
    val opened by rememberUpdatedState(selectedGroup != null)
    val coverGround = remember(list) {
        // With a title open the others are pale, and the shade for covers would only turn them grey. The page's own colour hides them.
        CoverGround({ if (opened) CoverGround.Between.Bare else CoverGround.Between.Measure }) { list.layoutInfo }
    }
    val ink = rememberCoverInk { under.value * coverGround.share * pull.shade() }
    DeclareShellTop(
        title = "", glass = glass, search = search, edge = false, scrolledUnderFraction = { under.value * pull.shade() },
        coverGround = coverGround, inlineTitle = { 0f },
        actions = listOf(ShellTopAction(stringResource(MR.strings.history), TsuzukiIcons.History, history)),
        leadingKey = "feed-days",
        status = true,
        selection = choice,
        leadingContent = {
            var menu by remember { mutableStateOf(false) }
            Box {
                val update = rememberPullAction()
                Row(Modifier.heightIn(min = 48.dp).clickable(enabled = !choosing, onClickLabel = stringResource(MR.strings.action_filter)) { menu = true }.semantics { update() }, verticalAlignment = Alignment.CenterVertically) {
                    PageTitle(heading, under = { under.value * coverGround.share * pull.shade() })
                    Icon(TsuzukiIcons.ChevronDown, null, Modifier.padding(start = 6.dp).size(16.dp),
                        tint = if (state.selectedChip == FeedChip.ALL) ink.color() else colors.accent)
                }
                FeedMenu(
                    open = menu, dismiss = { menu = false },
                    chips = FeedChip.entries.filter { it != FeedChip.MANGADEX || state.isMangaDexLoggedIn },
                    chosen = state.selectedChip, choose = model::setChip,
                    markAll = markAll, calendar = calendar,
                )
            }
        },
    )
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resume++; onPauseOrDispose {} }
    // On a tablet on its side a day with few titles would leave half of its line empty, so the next one follows it there, as in History.
    val shares = wide && LocalWindowWidthClass.current == WindowWidthClass.Expanded && !isLowScreen()
    val names = if (shares) state.dayGroups.keys.associateWith { feedDayText(it, clock.today) } else emptyMap()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val headline = type.headline
    val lines = remember(state.dayGroups, columns, pageWidth, names, density, headline) {
        val step = columnStep(columns, pageWidth)
        dayLines(
            state.dayGroups.toSortedMap(reverseOrder()).toList(), columns,
            if (!shares) null else { day ->
                val name = with(density) { measurer.measure(names.getValue(day), headline, softWrap = false, maxLines = 1).size.width.toDp() }
                ceil((name + DayGap) / step).toInt()
            },
        )
    }
    // A turned screen has other rows, so the place is kept by the cover at the top, not by its number.
    var topKey by rememberSaveable { mutableStateOf<String?>(null) }
    var topColumns by rememberSaveable { mutableIntStateOf(columns) }
    LaunchedEffect(list, columns, lines.isEmpty()) {
        if (lines.isEmpty()) return@LaunchedEffect
        val key = topKey
        if (topColumns != columns && key != null) {
            // An open title is what is being looked at, wherever the page stood.
            (selection.key?.takeIf { selectedGroup != null } ?: key).let { feedIndexOf(lines, it) }?.let { list.requestScrollToItem(it) }
        }
        topColumns = columns
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size > 0 }?.key as? String }
            .collect { if (it != null) topKey = it }
    }
    val panels = remember { HashMap<String, FeedPanelState>() }
    val scope = rememberCoroutineScope()
    val reduced = TsuzukiTheme.motion.reduced
    val buttons = with(LocalDensity.current) { 64.dp.roundToPx() }
    /** Opens or closes the title [key] in the row [rowKey], and brings the end of its panel into view as it opens. */
    fun tap(key: String, rowKey: String) {
        val before = selection
        selection = before.tap(key)
        if (selection.key == null) return
        scope.launch {
            // Its height is known once it has been laid out.
            repeat(2) { withFrameNanos {} }
            val panel = panels[rowKey] ?: return@launch
            val view = list.layoutInfo
            val row = view.visibleItemsInfo.firstOrNull { it.key == rowKey } ?: return@launch
            // What closes above it takes the row up by itself.
            val closing = panels.entries.sumOf { (other, state) ->
                val item = view.visibleItemsInfo.firstOrNull { it.key == other }
                if (state !== panel && item != null && item.index < row.index) state.shown().toInt() else 0
            }
            val top = row.offset - closing
            val covers = row.size - panel.shown().toInt()
            val end = view.viewportEndOffset - view.afterContentPadding
            // Fewer chapters at first where five have no room, so that all there is to tap ends above the bar.
            // The way to the others takes room as well, so it is looked at again.
            for (look in 1..3) {
                val shown = minOf(selection.limit, panel.title?.group?.chapters?.size ?: 0)
                val fits = fittingChapters(shown, covers + panel.needs - end, panel.row)
                if (selection.key != key || fits >= shown) break
                selection = selection.copy(limit = fits)
                repeat(2) { withFrameNanos {} }
            }
            val by = panelScroll(top, top + covers, panel.needs, end, buttons)
            if (by > 0) list.animateScrollBy(by.toFloat(), KasaneSprings.day(opening = true, reduced))
        }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalCoverGround provides coverGround) { PullPage(
            top = statusBarTopInset() + pageTitleHeight(), enabled = !choosing, list = list, atTop = { !list.canScrollBackward },
            onRefresh = model::refreshAll, onOpen = openTitle,
        ) {
            LargeTitleScaffold(title = "", state = list, glassContext = glass, largeTitles = false, bottomPadding = selectionClearance(choice, barHeight), itemSpacing = 0.dp, capContent = !wide) {
                if (state.isLoading) item { FeedSectionSkeleton(Modifier) }
                else if (state.loadError || state.followsError && state.selectedChip == FeedChip.MANGADEX) item {
                    ShellError(title = stringResource(MR.strings.tsuzuki_feed_load_error_title), description = stringResource(MR.strings.tsuzuki_feed_load_error_desc),
                        onRetry = { if (state.loadError) model.retryObservations() else model.refreshAll() })
                } else if (lines.isEmpty()) item {
                    FeedEmptyState(state.searchQuery?.let { stringResource(MR.strings.tsuzuki_feed_search_empty, it) } ?: stringResource(when (state.selectedChip) {
                        FeedChip.ALL -> MR.strings.tsuzuki_feed_empty_all
                        FeedChip.UNREAD -> MR.strings.tsuzuki_feed_empty_unread
                        FeedChip.MANGADEX -> MR.strings.tsuzuki_feed_empty_mangadex
                        FeedChip.LIBRARY -> MR.strings.tsuzuki_feed_empty_library
                    }))
                }
                lines.forEach { line ->
                    if (line.heading != null) item(line.heading, "heading") {
                        Box {
                            line.parts.filter { it.named }.forEach { part ->
                                val day = part.day
                                val groups = state.dayGroups.getValue(day)
                                Text(feedDayText(day, clock.today), Modifier.padding(start = columnStep(columns, pageWidth) * part.column).padding(horizontal = FeedEdge).heightIn(min = 48.dp)
                                    .clickable(enabled = !choosing && groups.any(::canMarkGroupRead), onClickLabel = stringResource(MR.strings.tsuzuki_mark_all_read)) { markDay(day, groups) }
                                    .padding(top = 16.dp, bottom = 8.dp), style = type.headline, color = colors.text)
                            }
                        }
                    }
                    val rowKey = line.key
                    // The panel is part of the row, so opening one adds nothing to the list and the rows below are only pushed.
                    item(rowKey, "covers") {
                        val open = line.parts.firstNotNullOfOrNull { part -> part.groups.firstOrNull { it === selectedGroup }?.let { PanelTitle(part.key(it), it) } }
                        val panel = remember { FeedPanelState(open != null) }
                        panel.show(open)
                        DisposableEffect(panel) {
                            panels[rowKey] = panel
                            onDispose { panels.remove(rowKey) }
                        }
                        Column {
                            Row(Modifier.fillMaxWidth().padding(horizontal = FeedEdge - RingSpace, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(CellGap)) {
                                var column = 0
                                line.parts.forEach { part ->
                                    repeat(part.column - column) { Spacer(Modifier.weight(1f)) }
                                    part.groups.forEach { group ->
                                        DayCover(group, selectedGroup, choosing, group.chapters.all { it.id in chosen }, Modifier.weight(1f),
                                            onClick = { if (choosing) model.change(group.chapters) else tap(part.key(group), rowKey) },
                                            hold = { model.change(group.chapters) }, open = { model.openTitle(group) })
                                    }
                                    column = part.column + part.groups.size
                                }
                                repeat(columns - column) { Spacer(Modifier.weight(1f)) }
                            }
                            val shown = line.parts.firstNotNullOfOrNull { part ->
                                part.groups.indexOfFirst { part.key(it) == panel.title?.key }.takeIf { it >= 0 }?.plus(part.column)
                            } ?: 0
                            val (start, width) = if (wide) panelPlace(shown, columns, pageWidth) else 0.dp to pageWidth
                            FeedPanel(
                                panel,
                                modifier = Modifier.padding(start = start).width(width).padding(horizontal = FeedEdge),
                            ) { title, live ->
                                FeedPanelBody(
                                    title, if (title.key == selection.key) selection.limit else FirstChapters,
                                    choosing = choosing, chosen = chosen, change = model::change,
                                    returns = resume, model = model, more = { if (!choosing) selection = selection.more() }, live = live, rowHeight = { panel.row = it },
                                )
                            }
                        }
                    }
                }
            }
        } }
        SelectionBar(choice, glass, Modifier.align(Alignment.BottomCenter), onHeight = { barHeight = it })
        CompositionLocalProvider(LocalShellBottomPadding provides selectionClearance(choice, barHeight).coerceAtLeast(shellBottomPadding())) {
            ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).statusToastPadding())
        }
    }
}

/** The menu under the page's name. Updating is what a pull does, and an action of the name for those who can't. */
@Composable
private fun BoxScope.FeedMenu(
    open: Boolean,
    dismiss: () -> Unit,
    chips: List<FeedChip>,
    chosen: FeedChip,
    choose: (FeedChip) -> Unit,
    markAll: () -> Unit,
    calendar: () -> Unit,
) {
    val source = rememberMenuMorphSource(borderless = true)
    // The name stays in sight, so the menu comes out of a small drop right under it.
    Box(Modifier.align(Alignment.BottomStart).offset(y = MenuPlace + 3.dp).size(MenuPlace).menuMorphSource(source)) {
        PullDownMenu(
            expanded = open, onDismissRequest = dismiss, paneTitle = stringResource(MR.strings.tsuzuki_feed), morphSource = source,
            // Wider with large text, so that every row stays one line.
            width = 260.dp * (1f + (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f) / 2f),
        ) {
            chips.forEach { chip ->
                val label = when (chip) {
                    FeedChip.ALL -> MR.strings.all
                    FeedChip.LIBRARY -> MR.strings.label_library
                    FeedChip.MANGADEX -> MR.strings.tsuzuki_mangadex_follows
                    FeedChip.UNREAD -> MR.strings.unread
                }
                val on = chip == chosen
                // The tick stands where the other rows have their icon, so all words begin on one line.
                PullDownMenuItem(
                    text = stringResource(label), onClick = { dismiss(); choose(chip) },
                    modifier = Modifier.semantics { role = Role.RadioButton; selected = on },
                    iconContent = { if (on) Icon(MaterialSymbols.Check, null) },
                )
            }
            PullDownSectionDivider()
            PullDownMenuItem(
                text = stringResource(MR.strings.tsuzuki_mark_all_read), icon = MaterialSymbols.DoneAll,
                onClick = { dismiss(); markAll() },
            )
            PullDownMenuItem(
                text = stringResource(MR.strings.tsuzuki_release_calendar), icon = MaterialSymbols.EventUpcoming,
                onClick = { dismiss(); calendar() },
            )
        }
    }
}

private val MenuPlace = 8.dp

@Composable
private fun DayCover(
    group: FeedTitleGroup,
    selectedGroup: FeedTitleGroup?,
    choosing: Boolean,
    chosen: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    /** A hold: starts choosing with this title, or changes it while choosing. */
    hold: () -> Unit,
    open: () -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val active = group === selectedGroup
    val change: AnimationSpec<Float> = if (TsuzukiTheme.motion.reduced) snap() else tween(ReadMillis, easing = M3Motion.Standard)
    // While choosing the covers are only chosen or not; the ring still says whose panel is open.
    val light = animateFloatAsState(if (choosing || active || selectedGroup == null) 1f else .48f, change, label = "cover light")
    val ring = animateFloatAsState(if (active) 1f else 0f, change, label = "cover ring")
    val select = stringResource(MR.strings.tsuzuki_select)
    Column(modifier.graphicsLayer { alpha = light.value }
        .semantics { selected = if (choosing) chosen else active }
        .combinedClickable(onClick = onClick, onLongClick = hold, onLongClickLabel = select)) {
        val cover = remember(group.mangaId, group.sourceId, group.isLibrary, group.coverUrl, group.coverLastModified) {
            MangaCover(group.mangaId, group.sourceId, group.isLibrary, group.coverUrl, group.coverLastModified)
        }
        Box(Modifier.fillMaxWidth()) {
        FeedCover(cover, CoverCorner, Modifier.fillMaxWidth().padding(RingSpace - RingWidth).drawWithContent {
            drawContent()
            // Half a dp over the cover, or the page would shine through between the two rounded edges.
            val wide = (RingWidth + 0.5.dp).toPx()
            if (ring.value > 0f) drawRoundRect(
                colors.accent, Offset(wide / 2, wide / 2), Size(size.width - wide, size.height - wide),
                CornerRadius((CoverCorner + RingWidth).toPx() - wide / 2), Stroke(wide), alpha = ring.value,
            )
        }.padding(RingWidth))
        CoverChoice(choosing, chosen, RoundedCornerShape(CoverCorner + RingWidth))
        }
        // The name of the open title is the way to its page. As high as a finger needs on every cover, so that opening one moves nothing.
        val page = stringResource(MR.strings.tsuzuki_open_title_page)
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(
            if (active && !choosing) {
                Modifier.combinedClickable(role = Role.Button, onClickLabel = page, onClick = open, onLongClick = hold, onLongClickLabel = select)
                    .semantics { contentDescription = "$page, ${group.mangaTitle}" }
            } else {
                Modifier
            },
        ).padding(horizontal = RingSpace).padding(top = 4.dp)) {
            Text(group.mangaTitle, color = colors.text,
                style = TsuzukiTheme.typography.footnote, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(MR.strings.tsuzuki_n_new, group.newCount), style = TsuzukiTheme.typography.caption1, color = colors.accent)
        }
    }
}
