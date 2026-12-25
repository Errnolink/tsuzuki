package dev.errnolink.tsuzuki.ui.history

import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import eu.kanade.tachiyomi.ui.home.HomeScreen
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.*
import androidx.compose.ui.unit.Dp
import dev.errnolink.tsuzuki.ui.feed.ReadingDates
import dev.errnolink.tsuzuki.ui.feed.localReadingDay
import dev.errnolink.tsuzuki.ui.library.libraryColumns
import dev.errnolink.tsuzuki.ui.next.NextLibraryAutoCellWidth
import dev.errnolink.tsuzuki.ui.shell.*
import dev.errnolink.tsuzuki.ui.states.HistoryEmptyState
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle as DayNameStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
internal fun DayHistory(toasts: ToastHostState, onFeed: () -> Unit, resume: (Long, Long) -> Unit) {
    val clock = localReadingDay()
    var query by rememberSaveable { mutableStateOf("") }
    val search = rememberTopBarSearch(query, { query = it }, stringResource(MR.strings.tsuzuki_search_history), onClose = { query = "" }, bottomHosted = true)
    LaunchedEffect(Unit) { TabToolRequests.historySearch.collect { search.state.expand() } }
    val calendar by remember(clock.zone) { readingCalendar(clock.zone) }.collectAsState(initial = null)
    val days = remember(calendar, query) { calendar?.matching(query) }
    // Choosing several entries, by history id. A cover stands for every entry of its title on that day.
    // Not kept over leaving the page: coming back starts with nothing chosen.
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    val choosing = chosen.isNotEmpty()
    val allBooks = remember(days) { days.orEmpty().values.flatMap { it.books } }
    LaunchedEffect(allBooks) { val live = allBooks.flatMap { it.entries }.map { it.historyId }.toSet(); if (chosen.isNotEmpty()) chosen = chosen.intersect(live) }
    fun toggle(book: DayTitle) {
        val ids = book.entries.map { it.historyId }.toSet()
        chosen = if (ids.all { it in chosen }) chosen - ids else chosen + ids
    }
    fun hold(book: DayTitle) {
        if (choosing) toggle(book) else chosen = chosen + book.entries.map { it.historyId }.toSet()
    }
    var picked by rememberSaveable(clock, query) { mutableStateOf<LocalDate?>(null) }
    val initial = remember(days, clock.today) { openingDay(clock.today, days?.keys.orEmpty()) }
    val date = picked ?: initial
    val pageWidth = tabPageWidth()
    val wide = fitsWide()
    val besideFits = wide && monthFitsBeside(pageWidth)
    // Where the month has room beside its day it is there from the start. A window folded to one column closes it again,
    // and what the reader chose with the arrow stays.
    var opened by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val expanded = opened ?: besideFits
    var month by rememberSaveable(date) { mutableStateOf(YearMonth.from(date)) }
    // A month that was paged to shows its own newest day; the picked one waits in its month.
    val shown = remember(days, date, month, expanded) {
        if (!expanded || month == YearMonth.from(date)) date else newestDayOf(month, days?.keys.orEmpty())
    }
    val books = shown?.let { days?.get(it) }?.books.orEmpty()
    /** What the page shows: with the month open that month, else the shown day; on a wide window the days that flow under it. */
    val takable = remember(days, shown, month, expanded, wide) {
        days.orEmpty().filterKeys { day -> if (wide && shown != null) day <= shown else if (expanded) YearMonth.from(day) == month else day == shown }
            .values.flatMap { it.books }.flatMap { it.entries }.map { it.historyId }.toSet()
    }
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val dates = remember(locale) { ReadingDates(locale) }
    val dayTitle = remember(shown, clock.today.year, dates) { shown?.let { dates.day(it, clock.today) }.orEmpty() }
    val title = when {
        expanded -> dates.month(month, clock.today)
        date == clock.today -> stringResource(MR.strings.relative_time_today)
        else -> dayTitle
    }
    val pref = remember { Injekt.get<LibraryPreferences>() }
    val mode by pref.displayMode().collectAsState()
    val beside = expanded && besideFits
    val monthWidth = besideMonthWidth(pageWidth)
    val (edge, flows, columns, across) = coverLines(mode, pageWidth, beside)
    val grid = rememberLazyStaggeredGridState()
    LaunchedEffect(query) { if (query.isNotEmpty()) grid.scrollToItem(0) }
    val glass = LocalShellGlass.current ?: rememberGlassContext()
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    val scope = rememberCoroutineScope()
    val under = remember(grid) { derivedStateOf { if (grid.firstVisibleItemIndex > 0) 1f else (grid.firstVisibleItemScrollOffset / 64f).coerceAtMost(1f) } }
    // The month stays where it is, so nothing dark may lie over it: its page keeps the plain edge.
    val coverGround = remember(grid, beside) { if (!beside) CoverGround { grid.layoutInfo } else null }
    fun toggle() {
        // The covers under the month stay when it closes.
        if (expanded && shown != null && shown != date) picked = shown
        opened = !expanded
        month = YearMonth.from(date)
        scope.launch { grid.scrollToItem(0) }
    }
    fun backToToday() {
        picked = clock.today
        // The day is often today already, and only the month was paged.
        month = YearMonth.from(clock.today)
        scope.launch { grid.scrollToItem(0) }
    }
    var remove by remember { mutableStateOf<List<Pair<LocalDate, DayTitle>>?>(null) }
    var barHeight by remember { mutableStateOf(0.dp) }
    val choice = if (choosing) historySelection(
        chosen.size, remove = {
            remove = days.orEmpty().flatMap { (day, dayBooks) -> dayBooks.books.filter { it.entries.all { entry -> entry.historyId in chosen } }.map { day to it } }
        },
        onSelectAll = { chosen = takable }, onInvert = { chosen = takable - chosen }, onEnd = { chosen = emptySet() },
    ) else null
    val front = LocalShellTopActive.current
    LaunchedEffect(choosing, front) {
        HomeScreen.showBottomNav(!choosing)
        if (!front && choosing) chosen = emptySet()
    }
    // Beside its day the month covers nothing, so Back is not spent on it. Choosing comes first.
    BackHandler(expanded && !besideFits && !choosing) { toggle() }
    val thisMonth = YearMonth.from(clock.today)
    val run = remember { PagingRun() }
    fun page(months: Long) {
        run.paged(SystemClock.uptimeMillis(), moves = months < 0 && month == thisMonth)
        month = month.plusMonths(months)
        scope.launch { grid.scrollToItem(0) }
    }
    // One pill, each with a finger's room of its own. Back to today comes in only while another month is open.
    val place = TsuzukiSpacing.touchTarget
    val previous = ShellTopAction(stringResource(MR.strings.tsuzuki_calendar_previous), TsuzukiIcons.ChevronLeft, { page(-1) }, room = place, inserted = true)
    val today = ShellTopAction(
        stringResource(MR.strings.tsuzuki_calendar_today), MaterialSymbols.Today,
        {
            if (run.goesOn(SystemClock.uptimeMillis())) { month = month.minusMonths(1); scope.launch { grid.scrollToItem(0) } } else backToToday()
        },
        active = true, room = place, inserted = true,
    )
    val next = ShellTopAction(stringResource(MR.strings.tsuzuki_calendar_next), TsuzukiIcons.ChevronRight, { page(1) }, enabled = month < thisMonth, room = place, inserted = true)
    val feed = ShellTopAction(stringResource(MR.strings.tsuzuki_feed), TsuzukiIcons.Rss, onFeed, room = if (expanded) place else null)
    val actions = if (!expanded) listOf(feed) else listOfNotNull(previous, today.takeIf { showsTodayButton(expanded, month, thisMonth) }, next, feed)
    val pickedDay: @Composable (Modifier) -> Unit = { place ->
        if (shown != null) PickedDay(if (month == thisMonth) dates.weekday(shown) else dayTitle, place)
    }
    DeclareShellTop(
        title = "", glass = glass, edge = false, search = search, scrolledUnderFraction = { under.value },
        coverGround = coverGround, inlineTitle = { 0f },
        leadingKey = "reading-date",
        leadingContent = {
            Row(Modifier.heightIn(min = pageTitleHeight()).clickable(onClickLabel = stringResource(if (expanded) MR.strings.tsuzuki_calendar_close else MR.strings.tsuzuki_calendar_open)) { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                // Beside the pill, or the bar in the middle, a long name gets a little smaller before it is cut.
                val room = LocalTitleRoom.current ?: titleRoom(pageWidth, capsuleWidth(actions)).takeIf { expanded }
                val titleStyle = if (room != null) fittingTitle(title, type.largeTitle, room) else type.largeTitle
                val ink = rememberCoverInk { if (beside) 0f else under.value * (coverGround?.share ?: 1f) }
                CoverText(title, ink, titleStyle, Modifier.weight(1f, fill = false).semantics { heading() })
                Icon(if (expanded) TsuzukiIcons.ChevronDown else TsuzukiIcons.ChevronRight, null, Modifier.padding(start = 6.dp).size(20.dp), tint = ink.color())
            }
        },
        actions = actions,
        selection = choice,
    )
    // A wide page has room for more than one day. An empty month says so, without the days before it.
    val earlier = remember(days, shown, wide) { if (wide && shown != null) days.orEmpty().filterKeys { it < shown }.toSortedMap(reverseOrder()).toList() else emptyList() }
    val dayName = { day: LocalDate -> if (expanded && month == YearMonth.from(day)) dates.weekday(day) else dates.day(day, clock.today) }
    val scale = LocalDensity.current.fontScale
    val lines = if (!flows) emptyList() else {
        val room = pageWidth - monthWidth - edge * 2
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val heading = type.headline
        remember(books, earlier, room, scale, density, heading, month, dates) {
            val all = (if (shown == null || books.isEmpty()) emptyList() else listOf(shown to books)) + earlier.map { it.first to it.second.books }
            linesOfDays(all.map { (day, read) ->
                val name = dayName(day)
                FlowDay(day, name, with(density) { measurer.measure(name, heading, softWrap = false, maxLines = 1).size.width.toDp() + 1.dp }, read)
            }, room, scale)
        }
    }
    val top = statusBarTopInset() + pageTitleHeight() + if (beside && !isLowScreen()) 18.dp else 10.dp
    val bottom = selectionClearance(choice, barHeight) + 20.dp
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalCoverGround provides coverGround) { LazyVerticalStaggeredGrid(
            columns = columns, state = grid, modifier = Modifier.fillMaxSize().floatingNavigationScroll(glass).glassSource(glass),
            contentPadding = PaddingValues(start = if (beside) monthWidth + edge else edge, end = edge, top = top, bottom = bottom),
            horizontalArrangement = Arrangement.spacedBy(TsuzukiLayout.gridColumnGap), verticalItemSpacing = TsuzukiLayout.gridRowGap,
        ) {
            // Days that flow say their names themselves.
            if (beside && (!flows || books.isEmpty())) item("day-title", span = StaggeredGridItemSpan.FullLine) {
                pickedDay(Modifier)
            }
            if (expanded && !beside) item("calendar", span = StaggeredGridItemSpan.FullLine) {
                Box(Modifier.restsWhile(choosing)) {
                Column {
                    MonthGrid(month, clock.today, shown, days.orEmpty(), locale) { picked = it }
                    pickedDay(Modifier.padding(top = 8.dp))
                }
                }
            }
            if (books.isEmpty()) item("empty", span = StaggeredGridItemSpan.FullLine) {
                when {
                    days == null -> SkeletonCaption(32.dp, .3f)
                    days.isNullOrEmpty() -> HistoryEmptyState(query.isNotBlank())
                    else -> Text(stringResource(if (shown == null) MR.strings.tsuzuki_history_no_reading_month else MR.strings.tsuzuki_history_no_reading), Modifier.padding(12.dp), color = colors.secondary)
                }
            }
                items(lines, key = { line -> line.first().let { "line-${it.day}-${it.books.first().cover.mangaId}" } }, span = { StaggeredGridItemSpan.FullLine }) { line ->
                    DaysLine(line, dayCoverWidth(pageWidth - monthWidth - edge * 2, scale), dayGap(pageWidth - monthWidth - edge * 2, scale)) { day, book ->
                        HistoryCover(book, choosing, book.entries.all { it.historyId in chosen }, { resume(book.cover.mangaId, book.entries.first().chapterId) }, { hold(book) })
                    }
                }
            // Other keys with the month open: the page would hold on to its first line and leave the month above the screen.
            if (!flows) items(books.chunked(across), key = { "$expanded-${it.first().cover.mangaId}" }, span = { StaggeredGridItemSpan.FullLine }) { line ->
                CoversLine(line, across) { book ->
                    HistoryCover(book, choosing, book.entries.all { it.historyId in chosen }, { resume(book.cover.mangaId, book.entries.first().chapterId) }, { hold(book) })
                }
            }
            if (!flows) earlier.forEach { (day, read) ->
                item("day-$day", span = StaggeredGridItemSpan.FullLine) {
                    Text(dayName(day), Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() }, color = colors.text, style = type.headline)
                }
                items(read.books.chunked(across), key = { "$day-${it.first().cover.mangaId}" }, span = { StaggeredGridItemSpan.FullLine }) { line ->
                    CoversLine(line, across) { book ->
                        HistoryCover(book, choosing, book.entries.all { it.historyId in chosen }, { resume(book.cover.mangaId, book.entries.first().chapterId) }, { hold(book) })
                    }
                }
            }
        } }
        if (beside) Box(
            Modifier.restsWhile(choosing).width(monthWidth).padding(start = TsuzukiTheme.spacing.gutter, end = 8.dp)
                .padding(top = top).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = bottom),
        ) {
            Column {
                val pick = { day: LocalDate ->
                    picked = day
                    scope.launch { grid.scrollToItem(0) }
                    Unit
                }
                MonthGrid(month, clock.today, shown, days.orEmpty(), locale, pick = pick)
                val before = month.minusMonths(1)
                Text(dates.month(before, clock.today), Modifier.padding(start = 4.dp, top = 24.dp, bottom = 6.dp).semantics { heading() }, color = colors.text, style = type.headline)
                MonthGrid(before, clock.today, shown, days.orEmpty(), locale, weekdays = false, pick = pick)
            }
        }
        SelectionBar(choice, glass, Modifier.align(Alignment.BottomCenter), onHeight = { barHeight = it })
        CompositionLocalProvider(LocalShellBottomPadding provides selectionClearance(choice, barHeight).coerceAtLeast(shellBottomPadding())) {
            ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).statusToastPadding())
        }
    }
    remove?.let { asks ->
        RemoveEntries(asks, chosen, dates, clock.today, dismiss = { remove = null }) { ids, entireTitle ->
            remove = null
            chosen = emptySet()
            scope.launch {
                val history = Injekt.get<RemoveHistory>()
                if (entireTitle) history.awaitManga(asks.map { it.second.cover.mangaId }.distinct()) else history.await(ids)
            }
        }
    }
}

/** How the covers of a day stand beside or under a month: the page's edge, whether days share a line, and the columns. */
internal data class CoverLines(val edge: Dp, val flows: Boolean, val columns: StaggeredGridCells, val across: Int)

@Composable
internal fun coverLines(mode: LibraryDisplayMode, pageWidth: Dp, beside: Boolean): CoverLines {
    val config = LocalConfiguration.current
    val pref = remember { Injekt.get<LibraryPreferences>() }
    val columnsPref = remember(config.orientation) { if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) pref.landscapeColumns() else pref.portraitColumns() }
    val count by columnsPref.collectAsState()
    val edge = if (mode == LibraryDisplayMode.List) TsuzukiTheme.spacing.gutter else TsuzukiLayout.gridEdge
    // With the width for it the month stands beside its day instead of pushing the covers down.
    // Beside the month the days follow each other along the line, so a day with one title leaves its line to the next.
    // A low window, a phone on its side, has no room for a line of days, let alone with large text: there the covers of a day fill
    // their lines as on every other page.
    val flows = beside && mode != LibraryDisplayMode.List && !isLowScreen()
    val room = pageWidth - edge * 2 - if (beside) besideMonthWidth(pageWidth) else 0.dp
    val columns = if (flows) StaggeredGridCells.Fixed(1) else if (beside && mode != LibraryDisplayMode.List) {
        // Counted from what the month leaves; the Library's own width would give a foldable one huge cover.
        StaggeredGridCells.Fixed(lineColumns(room))
    } else if (mode == LibraryDisplayMode.List || count > 0) {
        libraryColumns(count, (pageWidth - edge * 2).value, LocalWindowWidthClass.current, mode)
    } else StaggeredGridCells.Adaptive(NextLibraryAutoCellWidth(mode))
    val density = LocalDensity.current
    val across = remember(columns, room, density) { with(columns) { density.calculateCrossAxisCellSizes(with(density) { room.roundToPx() }, with(density) { TsuzukiLayout.gridColumnGap.roundToPx() }) }.size }
    return CoverLines(edge, flows, columns, across)
}

/** The day whose covers follow. */
@Composable
internal fun PickedDay(day: String, modifier: Modifier) {
    // Nearer to its covers than to what stands above it.
    Box(modifier.fillMaxWidth().heightIn(min = 48.dp).padding(bottom = 6.dp), contentAlignment = Alignment.BottomStart) {
        Text(day, color = TsuzukiTheme.colors.text, style = TsuzukiTheme.typography.headline)
    }
}

/** What the header leaves for the month's name and its chevron beside the pill. */
private fun titleRoom(pageWidth: Dp, pill: Dp): Dp = pageWidth - TsuzukiSpacing.gutter * 2 - 12.dp - pill

private val TitleChevron = 26.dp

@Composable
internal fun fittingTitle(title: String, style: TextStyle, room: Dp, chevron: Dp = TitleChevron): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = remember(title, style, density) { measurer.measure(title, style.forWords(title), softWrap = false, maxLines = 1).size.width }
    return with(density) {
        val share = ((room - chevron - 1.dp).toPx() / width).coerceIn(SmallestTitle, 1f)
        // In pixels: large text does not grow in step with its size in sp.
        if (share == 1f) style else style.copy(fontSize = (style.fontSize.toPx() * share).toSp())
    }
}

private const val SmallestTitle = 0.4f

/** The way back to today shows only while the month shown is not the one today is in. */
internal fun showsTodayButton(calendarOpen: Boolean, month: YearMonth, thisMonth: YearMonth): Boolean = calendarOpen && month != thisMonth

/** The month and its margins: never narrower than seven days need, and no more than a glance takes in. */
internal fun besideMonthWidth(pageWidth: Dp): Dp = (pageWidth * 0.45f).coerceIn(336.dp, 360.dp) + 24.dp

/** Whether two covers of 100 dp still stand beside the month. */
internal fun monthFitsBeside(pageWidth: Dp): Boolean = pageWidth - besideMonthWidth(pageWidth) - 32.dp >= 208.dp

/** Covers of a line beside the month where the days don't flow: counted from what the month leaves. */
private fun lineColumns(room: Dp): Int = (room / 116.dp).toInt().coerceIn(2, 6)

/** Covers that stand side by side in the [room] beside the month; large text makes them wider, so that their chapters stay on one line. */
internal fun dayColumns(room: Dp, fontScale: Float = 1f): Int =
    ((room + DayCoverGap) / (112.dp * fontScale.coerceIn(1f, 1.3f) + DayCoverGap)).toInt().coerceAtLeast(2)

/** Between two days. Where few covers fit, the days stand in the same columns as the covers of one day. */
internal fun dayGap(room: Dp, fontScale: Float = 1f): Dp = if (dayColumns(room, fontScale) <= 3) DayCoverGap else DayGap

internal fun dayCoverWidth(room: Dp, fontScale: Float = 1f): Dp = dayColumns(room, fontScale).let { (room - DayCoverGap * (it - 1)) / it }

private val DayCoverGap = 12.dp
private val DayGap = 32.dp

/** A day, or what of it one line holds; only its first line has the [name]. */
internal class FlowDay(val day: LocalDate, val name: String?, val nameWidth: Dp, val books: List<DayTitle>) {
    /**
     * The covers, or the name where that is longer. A name a little longer than its covers may stand over the gap that
     * follows the day, never over the next day: counted whole it took a cover's place from the next day and left a hole.
     */
    fun width(cover: Dp, gap: Dp): Dp = maxOf(cover * books.size + DayCoverGap * (books.size - 1), if (name == null) 0.dp else nameWidth - gap)
}

/** The days along the lines of a page [room] wide: a day starts where the one before it ends, if it fits there whole. */
internal fun linesOfDays(days: List<FlowDay>, room: Dp, fontScale: Float = 1f): List<List<FlowDay>> {
    val columns = dayColumns(room, fontScale)
    val cover = dayCoverWidth(room, fontScale)
    val gap = dayGap(room, fontScale)
    val lines = mutableListOf<MutableList<FlowDay>>()
    var left = 0.dp
    days.forEach { day ->
        day.books.chunked(columns).forEachIndexed { index, books ->
            val part = FlowDay(day.day, day.name.takeIf { index == 0 }, day.nameWidth, books)
            val width = part.width(cover, gap)
            if (index == 0 && lines.isNotEmpty() && width + gap <= left + 0.5.dp) {
                lines.last() += part
                left -= width + gap
            } else {
                lines += mutableListOf(part)
                left = room - width
            }
        }
    }
    return lines
}

/** Where the covers of a line stand. */
private val CoverFoot = HorizontalAlignmentLine(::minOf)

/** Days side by side: their names on one line, and the feet of their covers on another. */
@Composable
internal fun DaysLine(days: List<FlowDay>, cover: Dp, dayGap: Dp, book: @Composable (LocalDate, DayTitle) -> Unit) {
    Layout(
        content = {
            days.forEach { day ->
                Text(day.name.orEmpty(), if (day.name == null) Modifier else Modifier.semantics { heading() }, color = TsuzukiTheme.colors.text, style = TsuzukiTheme.typography.headline, softWrap = false, maxLines = 1)
                day.books.forEach { book(day.day, it) }
            }
        },
        modifier = Modifier.padding(bottom = 10.dp),
    ) { measurables, constraints ->
        val gap = DayCoverGap.roundToPx()
        val width = Constraints.fixedWidth(cover.roundToPx())
        val names = mutableListOf<Triple<Placeable, Int, Boolean>>()
        val covers = mutableListOf<Pair<Placeable, Int>>()
        var next = 0
        var x = 0f
        days.forEach { day ->
            names += Triple(measurables[next++].measure(Constraints(maxWidth = constraints.maxWidth)), x.roundToInt(), day.name != null)
            day.books.forEachIndexed { index, _ ->
                covers += measurables[next++].measure(width) to (x + index * (cover.toPx() + gap)).roundToInt()
            }
            x += day.width(cover, dayGap).toPx() + dayGap.toPx()
        }
        val top = names.filter { it.third }.maxOfOrNull { it.first.height }?.plus(12.dp.roundToPx()) ?: 0
        fun foot(item: Placeable) = item[CoverFoot].takeIf { it != AlignmentLine.Unspecified } ?: item.height
        val ground = top + covers.maxOf { foot(it.first) }
        layout(constraints.maxWidth, covers.maxOf { ground - foot(it.first) + it.first.height }) {
            names.forEach { (name, at, shown) -> if (shown) name.placeRelative(at, 0) }
            covers.forEach { (item, at) -> item.placeRelative(at, ground - foot(item)) }
        }
    }
}

/**
 * The question before entries leave the history. For one title on one day it is the question there always was: the day's
 * entries to tick, and every chapter of the title instead. Several titles are listed each under its name; [chosen] are ticked.
 */
@Composable
private fun RemoveEntries(asks: List<Pair<LocalDate, DayTitle>>, chosen: Set<Long>, dates: ReadingDates, today: LocalDate, dismiss: () -> Unit, confirm: (List<Long>, Boolean) -> Unit) {
    val selected = remember(asks) { chosen.toMutableStateList() }
    var allDays by remember { mutableStateOf(false) }
    val one = asks.singleOrNull()?.second
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Text(if (one != null) stringResource(MR.strings.tsuzuki_history_remove_day, one.title, dates.day(asks.first().first, today)) else stringResource(MR.strings.tsuzuki_history_remove_selected, chosen.size))
        },
        text = {
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(allDays, role = Role.Checkbox) { allDays = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allDays, null)
                    Text(stringResource(MR.strings.dialog_with_checkbox_reset), Modifier.padding(start = 10.dp))
                }
                if (!allDays && (one == null || one.entries.size > 1)) LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(asks.flatMap { (day, book) -> book.entries.map { Triple(day, book, it) } }, key = { it.third.historyId }) { (day, book, entry) ->
                        val checked = entry.historyId in selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                            if (it) selected.add(entry.historyId) else selected.remove(entry.historyId)
                        }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, null)
                            Column(Modifier.padding(start = 10.dp)) {
                                // Several titles: each entry says whose it is, once per title.
                                if (one == null && book.entries.first() === entry) {
                                    Text("${book.title}, ${dates.day(day, today)}", style = TsuzukiTheme.typography.footnote, color = TsuzukiTheme.colors.secondary)
                                }
                                Text(entry.name)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = allDays || selected.isNotEmpty(), onClick = { confirm(selected.toList(), allDays) }) {
                Text(stringResource(MR.strings.action_remove))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(MR.strings.action_cancel)) } },
    )
}

/** Covers of one line stand on the same ground, and the next line begins under the longest words, so no place stays empty. */
@Composable
internal fun CoversLine(books: List<DayTitle>, across: Int, cover: @Composable (DayTitle) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(TsuzukiLayout.gridColumnGap)) {
        books.forEach { book -> key(book.cover.mangaId) { Box(Modifier.weight(1f).alignBy(CoverFoot)) { cover(book) } } }
        repeat(across - books.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** A cover, whole, that tells its line where it ends. */
@Composable
internal fun FootedCover(book: DayTitle) = ShellCover(
    book.cover, book.title,
    Modifier.fillMaxWidth().layout { measurable, constraints ->
        val cover = measurable.measure(constraints)
        layout(cover.width, cover.height, mapOf(CoverFoot to cover.height)) { cover.place(0, 0) }
    }.clip(coverShape()),
    hero = false,
)

@Composable
private fun HistoryCover(book: DayTitle, choosing: Boolean, chosen: Boolean, resume: () -> Unit, hold: () -> Unit) {
    val select = stringResource(MR.strings.tsuzuki_select)
    val to = stringResource(MR.strings.tsuzuki_range_to)
    val numbers = remember(book, to) { chapterRanges(book.entries.map { it.number }.filter { it >= 0 }, to) }
    val unknown = remember(book) { book.entries.filter { it.number < 0 }.joinToString(", ") { it.name } }
    val label = listOfNotNull(numbers.takeIf { it.isNotEmpty() }?.let { stringResource(MR.strings.tsuzuki_ch_short, it) }, unknown.takeIf { it.isNotEmpty() }).joinToString(", ")
    Column(
        Modifier.fillMaxWidth().semantics { if (choosing) selected = chosen }.combinedClickable(
            onClick = if (choosing) hold else resume, onLongClick = hold,
            onClickLabel = stringResource(if (choosing) MR.strings.tsuzuki_select else MR.strings.tsuzuki_resume_next_chapter),
            onLongClickLabel = stringResource(MR.strings.tsuzuki_select),
        ),
        verticalArrangement = Arrangement.spacedBy(TsuzukiLayout.gridWordsGap),
    ) {
        Box { FootedCover(book); CoverChoice(choosing, chosen) }
        Text(label, color = TsuzukiTheme.colors.secondary, style = TsuzukiTheme.typography.footnote,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MonthGrid(month: YearMonth, today: LocalDate, date: LocalDate?, days: Map<LocalDate, DayBooks>, locale: Locale, weekdays: Boolean = true, pick: (LocalDate) -> Unit) {
    val colors = TsuzukiTheme.colors
    MonthDays(
        month, date, locale, weekdays,
        count = { days[it]?.count ?: 0 }, spoken = { stringResource(MR.strings.tsuzuki_n_chapters_count, it) },
        closed = { it > today }, closedFill = colors.background, closedInk = colors.secondary.copy(alpha = .5f), pick = pick,
    )
}

/** The days of a month, coloured by how much each holds. [closed] days can't be opened. */
@Composable
internal fun MonthDays(
    month: YearMonth,
    date: LocalDate?,
    locale: Locale,
    weekdays: Boolean,
    count: (LocalDate) -> Int,
    spoken: @Composable (Int) -> String,
    closed: (LocalDate) -> Boolean,
    closedFill: Color,
    closedInk: Color,
    pick: (LocalDate) -> Unit,
) {
    val first = firstWeekday(locale)
    val offset = (month.atDay(1).dayOfWeek.value - first.value + 7) % 7
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    val fullDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxOf(maxWidth, 336.dp)
        Column(Modifier.horizontalScroll(rememberScrollState()).width(width)) {
            if (weekdays) Row {
                repeat(7) { i ->
                    Text(first.plus(i.toLong()).getDisplayName(DayNameStyle.NARROW_STANDALONE, locale), Modifier.weight(1f).padding(vertical = 6.dp),
                        color = colors.secondary, style = type.caption1, textAlign = TextAlign.Center)
                }
            }
            repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                Row {
                    repeat(7) { column ->
                        val number = week * 7 + column + 1 - offset
                        if (number !in 1..month.lengthOfMonth()) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            val day = month.atDay(number)
                            val held = count(day)
                            val shut = closed(day)
                            val fill = if (shut) closedFill else lerp(colors.grouped, colors.accent, heatLevel(held) / 4f)
                            val ink = if (fill.luminance() > .179f) Color.Black else Color.White
                            val ring = if (day == date) Modifier.border(2.dp, colors.text, RoundedCornerShape(15.dp)) else Modifier
                            val words = day.format(fullDate) + ", " + spoken(held)
                            Box(Modifier.weight(1f).height(48.dp).clickable(enabled = !shut) { pick(day) }
                                .semantics { selected = day == date; contentDescription = words }
                                .then(ring).padding(3.dp).background(fill, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                Text(number.toString(), Modifier.clearAndSetSemantics {}, color = if (shut) closedInk else ink,
                                    style = type.footnote, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}
