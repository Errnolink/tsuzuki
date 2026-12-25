package dev.errnolink.tsuzuki.ui.updates

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.ChevronLeft
import dev.errnolink.tsuzuki.designsystem.ChevronRight
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.LargeTitleScaffold
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.ui.feed.ReadingDates
import dev.errnolink.tsuzuki.ui.feed.localReadingDay
import dev.errnolink.tsuzuki.ui.history.CoversLine
import dev.errnolink.tsuzuki.ui.history.DayTitle
import dev.errnolink.tsuzuki.ui.history.DaysLine
import dev.errnolink.tsuzuki.ui.history.FlowDay
import dev.errnolink.tsuzuki.ui.history.FootedCover
import dev.errnolink.tsuzuki.ui.history.MonthDays
import dev.errnolink.tsuzuki.ui.history.PagingRun
import dev.errnolink.tsuzuki.ui.history.PickedDay
import dev.errnolink.tsuzuki.ui.history.besideMonthWidth
import dev.errnolink.tsuzuki.ui.history.coverLines
import dev.errnolink.tsuzuki.ui.history.dayCoverWidth
import dev.errnolink.tsuzuki.ui.history.dayGap
import dev.errnolink.tsuzuki.ui.history.fittingTitle
import dev.errnolink.tsuzuki.ui.history.linesOfDays
import dev.errnolink.tsuzuki.ui.history.monthFitsBeside
import dev.errnolink.tsuzuki.ui.history.showsTodayButton
import dev.errnolink.tsuzuki.ui.shell.CoverGround
import dev.errnolink.tsuzuki.ui.shell.DeclareShellTop
import dev.errnolink.tsuzuki.ui.shell.LocalCoverGround
import dev.errnolink.tsuzuki.ui.shell.LocalShellGlass
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.LocalPullPanel
import dev.errnolink.tsuzuki.ui.shell.ShellUpdate
import dev.errnolink.tsuzuki.ui.shell.rememberPullAction
import dev.errnolink.tsuzuki.ui.shell.shade
import dev.errnolink.tsuzuki.ui.shell.ShellScrollEdge
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.SkeletonCaption
import dev.errnolink.tsuzuki.ui.shell.clearOfSides
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import dev.errnolink.tsuzuki.ui.shell.shellBottomPadding
import dev.errnolink.tsuzuki.ui.shell.statusBarTopInset
import dev.errnolink.tsuzuki.ui.shell.tabPageWidth
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.launch
import mihon.feature.upcoming.UpcomingScreenModel
import mihon.feature.upcoming.UpcomingUIModel
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What is expected on each day, the nearest day first. */
internal fun releasesByDay(items: List<UpcomingUIModel>): Map<LocalDate, List<Manga>> = buildMap<LocalDate, MutableList<Manga>> {
    var day: LocalDate? = null
    items.forEach { item ->
        when (item) {
            is UpcomingUIModel.Header -> day = item.date
            is UpcomingUIModel.Item -> day?.let { getOrPut(it) { mutableListOf() } += item.manga }
        }
    }
}.toSortedMap()

/** The day a month opens on: the one that was picked in it, today, or the first with a release. Null for a month without any. */
internal fun releaseDay(month: YearMonth, picked: LocalDate?, today: LocalDate, expected: Set<LocalDate>): LocalDate? = when {
    picked != null && YearMonth.from(picked) == month -> picked
    today in expected && YearMonth.from(today) == month -> today
    else -> expected.filter { YearMonth.from(it) == month }.minOrNull()
}

/** The days that follow the one shown, or that follow the start of a month without any, in later months too. */
internal fun daysAfter(shown: LocalDate?, month: YearMonth, expected: Set<LocalDate>): List<LocalDate> =
    expected.filter { if (shown != null) it > shown else it >= month.atDay(1) }.sorted()

/** The release calendar on History's page: its pill, its month and its covers, with the days that come instead of those that were. */
@Composable
internal fun DayReleases(
    state: UpcomingScreenModel.State,
    setMonth: (YearMonth) -> Unit,
    open: (Manga) -> Unit,
    showUpdating: () -> Unit,
    hideUpdating: () -> Unit,
    predicts: Boolean,
) {
    val navigator = LocalNavigator.currentOrThrow
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clock = localReadingDay()
    val toUpdate = state.isShowingUpdatingMangas
    val source = if (toUpdate) state.updatingItems else state.items
    val loading = if (toUpdate) state.isLoadingUpdating else state.isLoadingUpcoming
    val releases = remember(source) { releasesByDay(source) }
    val titles = remember(source) { source.filterIsInstance<UpcomingUIModel.Item>().associate { it.manga.id to it.manga } }
    val books = remember(releases) { releases.mapValues { (_, titles) -> titles.map { DayTitle(it.title, it.asMangaCover(), emptyList()) } } }
    var picked by rememberSaveable(clock, toUpdate) { mutableStateOf<LocalDate?>(null) }
    val month = state.selectedYearMonth
    val shown = remember(month, picked, clock, books) { releaseDay(month, picked, clock.today, books.keys) }
    val after = remember(shown, month, books) { daysAfter(shown, month, books.keys) }

    val list = rememberLazyListState()
    val pageWidth = tabPageWidth()
    val low = isLowScreen()
    val beside = fitsWide() && monthFitsBeside(pageWidth)
    val monthWidth = besideMonthWidth(pageWidth)
    val mode by remember { Injekt.get<LibraryPreferences>() }.displayMode().collectAsState()
    // A list of titles has no cover size to follow.
    val (edge, flows, _, across) = coverLines(if (mode == LibraryDisplayMode.List) LibraryDisplayMode.default else mode, pageWidth, beside)
    val room = pageWidth - edge * 2 - if (beside) monthWidth else 0.dp
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    val locale = LocalConfiguration.current.locales[0]
    val dates = remember(locale) { ReadingDates(locale) }
    val name = remember(month, clock, dates) { dates.month(month, clock.today) }
    val today = stringResource(MR.strings.relative_time_today)
    val tomorrow = pluralStringResource(MR.plurals.upcoming_relative_time, 1, 1)
    val dayName = { day: LocalDate ->
        when {
            day == clock.today -> today
            day == clock.today.plusDays(1) -> tomorrow
            YearMonth.from(day) == month -> dates.weekday(day)
            else -> dates.day(day, clock.today)
        }
    }

    // The buttons outlive the composition that made them, so they ask for the month when they are tapped.
    val currentMonth by rememberUpdatedState(month)
    val thisMonth = YearMonth.from(clock.today)
    val run = remember { PagingRun() }
    fun show(to: YearMonth) {
        setMonth(to)
        scope.launch { list.scrollToItem(0) }
    }
    fun page(months: Long) {
        run.paged(SystemClock.uptimeMillis(), moves = months < 0 && currentMonth == thisMonth)
        show(currentMonth.plusMonths(months))
    }
    fun pick(day: LocalDate) {
        picked = day
        setMonth(YearMonth.from(day))
        // Beside its days the month stays, and they begin again at the top.
        if (beside) scope.launch { list.scrollToItem(0) }
    }
    val place = TsuzukiSpacing.touchTarget
    val actions = listOfNotNull(
        ShellTopAction(stringResource(MR.strings.tsuzuki_calendar_previous), TsuzukiIcons.ChevronLeft, { page(-1) }, room = place, inserted = true),
        ShellTopAction(
            stringResource(MR.strings.tsuzuki_calendar_today), MaterialSymbols.Today,
            {
                if (run.goesOn(SystemClock.uptimeMillis())) {
                    show(currentMonth.minusMonths(1))
                } else {
                    picked = null
                    show(thisMonth)
                }
            },
            active = true, room = place, inserted = true,
        ).takeIf { showsTodayButton(true, month, thisMonth) },
        ShellTopAction(stringResource(MR.strings.tsuzuki_calendar_next), TsuzukiIcons.ChevronRight, { page(1) }, room = place, inserted = true),
        ShellTopAction(
            stringResource(MR.strings.tsuzuki_more_actions), TsuzukiIcons.Ellipsis, {}, active = toUpdate, room = place, inserted = true,
            menuTitle = stringResource(MR.strings.tsuzuki_more_actions),
            menu = listOfNotNull(
                PullDownAction(stringResource(MR.strings.tsuzuki_releases_to_update), icon = MenuSymbols.Trending, selected = toUpdate) {
                    if (toUpdate) hideUpdating() else showUpdating()
                }.takeIf { predicts },
                PullDownAction(stringResource(MR.strings.upcoming_guide), icon = MenuSymbols.Info) { uriHandler.openUri(Constants.URL_HELP_UPCOMING) },
            ),
        ),
    )
    val glass = LocalShellGlass.current ?: rememberGlassContext()
    val pull = LocalPullPanel.current
    val under = remember(list) { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / 64f).coerceAtMost(1f) } }
    // As on History's page: nothing dark lies over a month that stays.
    val coverGround = remember(list, beside) { if (!beside) CoverGround { list.layoutInfo } else null }
    // A low screen has no line to spare for the name: it stands in the header.
    val inHeader = low && beside
    DeclareShellTop(
        title = if (inHeader) name else "", glass = glass, navigateUp = { navigator.pop() }, edge = false,
        scrolledUnderFraction = { if (beside) 0f else under.value * pull.shade() }, coverGround = coverGround, inlineTitle = { if (inHeader) 1f else 0f }, actions = actions,
    )

    val update = rememberPullAction()
    val monthName: @Composable (Dp) -> Unit = { width ->
        Text(name, Modifier.padding(top = 8.dp, bottom = 6.dp).semantics { heading(); update() }, color = colors.text,
            style = fittingTitle(name, type.largeTitle, width, chevron = 0.dp), maxLines = 1, softWrap = false)
    }
    val monthDays: @Composable (YearMonth, Boolean) -> Unit = { of, weekdays ->
        MonthDays(
            of, shown, locale, weekdays,
            count = { books[it]?.size ?: 0 }, spoken = { stringResource(MR.strings.tsuzuki_n_expected_releases, it) },
            closed = { it < clock.today && it !in books }, closedFill = colors.grouped, closedInk = colors.secondary, pick = ::pick,
        )
    }
    val days = (if (shown == null || shown !in books) emptyList() else listOf(shown)) + after
    val side = Modifier.padding(start = if (beside) monthWidth + edge else edge, end = edge)
    val tile: @Composable (DayTitle) -> Unit = { book -> ReleaseCover(book) { titles[book.cover.mangaId]?.let(open) } }

    ShellUpdate(list, onUpdate = { scope.launchNonCancellable { LibraryUpdateJob.startNow(context) } }) {
        CompositionLocalProvider(LocalCoverGround provides coverGround) {
            val lines = if (!flows) emptyList() else {
                val scale = LocalDensity.current.fontScale
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                remember(days, books, room, scale, density, type, month, dates) {
                    linesOfDays(days.map { day ->
                        val words = dayName(day)
                        FlowDay(day, words, with(density) { measurer.measure(words, type.headline, softWrap = false, maxLines = 1).size.width.toDp() + 1.dp }, books.getValue(day))
                    }, room, scale)
                }
            }
            LargeTitleScaffold(
                title = "", state = list, glassContext = glass, largeTitles = false, bottomPadding = shellBottomPadding(),
                itemSpacing = 0.dp, capContent = false,
            ) {
                // The first day begins level with the month's name.
                if (beside && !low) item("room") { Spacer(Modifier.height(10.dp)) }
                if (!beside) item("calendar", "calendar") {
                    Column(side) {
                        monthName(room)
                        monthDays(month, true)
                    }
                }
                if (loading) {
                    item("loading") { SkeletonCaption(0.dp, .3f, side) }
                } else if (books.isEmpty()) {
                    item("empty") {
                        Box(side) { ShellEmpty(stringResource(MR.strings.tsuzuki_releases_empty_title), stringResource(MR.strings.tsuzuki_releases_empty_desc)) }
                    }
                } else {
                    if (shown == null || shown !in books) item("none") {
                        Column(side.padding(bottom = 10.dp)) {
                            if (shown != null) PickedDay(dayName(shown), Modifier)
                            Text(
                                stringResource(if (shown == null) MR.strings.tsuzuki_releases_none_month else MR.strings.tsuzuki_releases_none_day),
                                Modifier.padding(top = if (shown == null) 16.dp else 0.dp), color = colors.secondary,
                            )
                        }
                    }
                    if (flows) {
                        items(lines, key = { line -> line.first().let { "line-${it.day}-${it.books.first().cover.mangaId}" } }, contentType = { "days" }) { line ->
                            val scale = LocalDensity.current.fontScale
                            Box(side.padding(bottom = TsuzukiLayout.gridRowGap)) { DaysLine(line, dayCoverWidth(room, scale), dayGap(room, scale)) { _, book -> tile(book) } }
                        }
                    } else {
                        days.forEach { day -> releases(day, dayName(day), books.getValue(day), across, TsuzukiLayout.gridRowGap, side, tile) }
                    }
                }
            }
        }
        // The header's own shade would lie over the month as well, which doesn't move.
        if (beside) ShellScrollEdge(
            { under.value },
            Modifier.clearOfSides().padding(start = monthWidth).fillMaxWidth().height(statusBarTopInset() + TsuzukiTopBar.bodyHeightDp.dp + 24.dp),
        )
        if (beside) Column(
            Modifier.clearOfSides().width(monthWidth).padding(start = TsuzukiTheme.spacing.gutter, end = 8.dp)
                .padding(top = statusBarTopInset() + TsuzukiTopBar.bodyHeightDp.dp).fillMaxHeight()
                .verticalScroll(rememberScrollState()).padding(bottom = shellBottomPadding() + 20.dp),
        ) {
            if (!inHeader) monthName(monthWidth - TsuzukiTheme.spacing.gutter - 8.dp)
            monthDays(month, true)
            val next = month.plusMonths(1)
            Text(dates.month(next, clock.today), Modifier.padding(start = 4.dp, top = 24.dp, bottom = 6.dp).semantics { heading() }, color = colors.text, style = type.headline)
            monthDays(next, false)
        }
    }
}

private fun LazyListScope.releases(
    day: LocalDate,
    name: String,
    books: List<DayTitle>,
    across: Int,
    gap: Dp,
    side: Modifier,
    tile: @Composable (DayTitle) -> Unit,
) {
    item("day-$day", "day") { Box(side) { PickedDay(name, Modifier.semantics { heading() }) } }
    items(books.chunked(across), key = { "$day-${it.first().cover.mangaId}" }, contentType = { "covers" }) { line ->
        Box(side.padding(bottom = gap)) { CoversLine(line, across, tile) }
    }
}

@Composable
private fun ReleaseCover(book: DayTitle, open: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(MR.strings.action_show_manga), onClick = open),
        verticalArrangement = Arrangement.spacedBy(TsuzukiLayout.gridWordsGap),
    ) {
        FootedCover(book)
        Text(book.title, color = TsuzukiTheme.colors.text, style = TsuzukiTheme.typography.footnote, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
