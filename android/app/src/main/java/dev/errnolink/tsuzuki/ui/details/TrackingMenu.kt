package dev.errnolink.tsuzuki.ui.details

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.LocalSubmenuHolder
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MenuControlRow
import dev.errnolink.tsuzuki.designsystem.MenuHeaderRow
import dev.errnolink.tsuzuki.designsystem.MenuLine
import dev.errnolink.tsuzuki.designsystem.MenuRoundButton
import dev.errnolink.tsuzuki.designsystem.MenuStepper
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.MenuTyping
import dev.errnolink.tsuzuki.designsystem.MenuValueButton
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.PullDownSubmenuItem
import dev.errnolink.tsuzuki.designsystem.PullDownSubmenuOption
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.designsystem.SubmenuData
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.ui.manga.track.TrackItem
import eu.kanade.tachiyomi.util.system.openInBrowser
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Where the field stands that is typed into, so that the keyboard does not cover it. */
@Stable
internal class KeyboardRoom {
    /** Its lower edge in the window while the menu is at its own place. */
    var fieldBottom by mutableFloatStateOf(Float.NaN)
    var lift = 0
}

/** Moves a menu up, and only as far as its field would else be under the keyboard. */
internal fun Modifier.aboveKeyboard(room: KeyboardRoom): Modifier = composed {
    val ime = WindowInsets.ime
    val window = LocalWindowInfo.current
    offset {
        val keyboard = ime.getBottom(this)
        val bottom = room.fieldBottom
        val top = window.containerSize.height - keyboard
        room.lift = if (keyboard == 0 || bottom.isNaN()) 0 else (bottom + 8.dp.toPx() - top).toInt().coerceAtLeast(0)
        IntOffset(0, -room.lift)
    }
}

@Composable
private fun KeyboardRoom.field(): Modifier {
    DisposableEffect(this) { onDispose { fieldBottom = Float.NaN } }
    return Modifier.onGloballyPositioned { fieldBottom = it.positionInWindow().y + it.size.height + lift }
}

/**
 * Tracking, changed where it is shown. One tracker opens at once. Several begin with their list, and a
 * tap on one turns the same menu to it.
 */
@Composable
internal fun TrackingMenu(state: TrackingMenuState, keyboardRoom: KeyboardRoom, onAddTracker: () -> Unit) {
    if (state.loading) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(2) { Skeleton(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(TsuzukiCorners.group))) }
        }
        return
    }
    val linked = state.linked
    val page = state.current(linked)
    val several = linked.size > 1
    val submenu = LocalSubmenuHolder.current
    // The menu itself leaves the back gesture to its deeper pages.
    BackHandler(enabled = state.deeper) {
        if (submenu?.activeSubmenu != null) submenu.activeSubmenu = null else state.page = page.above()
    }
    val reduced = TsuzukiTheme.motion.reduced
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            if (reduced) {
                (fadeIn(M3Motion.reducedFade()) togetherWith fadeOut(M3Motion.reducedFade())) using SizeTransform(clip = false) { _, _ -> snap() }
            } else {
                (fadeIn(tween(M3Motion.Short4, M3Motion.Short2)) togetherWith fadeOut(tween(M3Motion.Short2))) using
                    SizeTransform(clip = false) { _, _ -> tween(M3Motion.Medium2, easing = M3Motion.Standard) }
            }
        },
        label = "Tracking menu page",
    ) { shown ->
        Column(Modifier.fillMaxWidth()) {
            // The page that leaves keeps its tracker while it fades.
            fun item(id: Long) = linked.firstOrNull { it.tracker.id == id }
            when (shown) {
                TrackingPage.Trackers -> TrackerList(linked, onOpen = { state.page = TrackingPage.One(it.tracker.id) }, onAddTracker)
                is TrackingPage.One -> item(shown.trackerId)?.let {
                    TrackerPage(state, it, keyboardRoom, onBack = { state.page = shown.above() }.takeIf { several }, onAddTracker)
                }
                is TrackingPage.Date -> item(shown.trackerId)?.let {
                    DatePage(state, it, shown.start, keyboardRoom, onBack = { state.page = shown.above() })
                }
            }
        }
    }
}

private fun TrackingPage.above(): TrackingPage? = if (this is TrackingPage.Date) TrackingPage.One(trackerId) else null

@Composable
private fun TrackerList(linked: List<TrackItem>, onOpen: (TrackItem) -> Unit, onAddTracker: () -> Unit) {
    val short = stringResource(MR.strings.tsuzuki_ch_short)
    val ofTotal = stringResource(MR.strings.tsuzuki_ch_of_total)
    if (linked.isEmpty()) {
        TsuzukiText(
            stringResource(MR.strings.tsuzuki_no_linked_trackers),
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            color = TsuzukiTheme.colors.secondary,
        )
    }
    linked.forEach { item ->
        val track = item.track!!
        PullDownMenuItem(
            text = item.tracker.name,
            // The place under the name, so a long name keeps its line.
            subtitle = listOfNotNull(
                item.tracker.getStatus(track.status)?.let { stringResource(it) },
                trackingPanelChapterLabel(track, short, ofTotal),
            ).joinToString("\u2003").ifEmpty { null },
            iconContent = { TrackerLogo(item.tracker, 24.dp) },
            onClick = { onOpen(item) },
            trailing = { MenuChevron() },
        )
    }
    MenuLine()
    PullDownMenuItem(stringResource(MR.strings.tsuzuki_add_tracker), onAddTracker, icon = MenuSymbols.Add)
}

@Composable
private fun TrackerPage(state: TrackingMenuState, item: TrackItem, keyboardRoom: KeyboardRoom, onBack: (() -> Unit)?, onAddTracker: () -> Unit) {
    val track = item.track!!
    val tracker = item.tracker
    val context = LocalContext.current
    val submenu = LocalSubmenuHolder.current
    MenuHeaderRow(Modifier.padding(end = 9.dp)) {
        if (onBack != null) {
            MenuRoundButton(MenuSymbols.ChevronBack, stringResource(MR.strings.tsuzuki_back), onBack, filled = false)
        } else {
            Spacer(Modifier.width(16.dp))
        }
        TrackerLogo(tracker, 28.dp)
        TsuzukiText(
            tracker.name,
            Modifier.weight(1f).padding(start = 12.dp),
            TsuzukiTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (track.remoteUrl.isNotBlank()) {
            MenuRoundButton(MenuSymbols.OpenOutside, stringResource(MR.strings.action_open_in_browser), { context.openInBrowser(track.remoteUrl) })
        }
        // The list has its own row for it.
        if (onBack == null) MenuRoundButton(MenuSymbols.Add, stringResource(MR.strings.tsuzuki_add_tracker), onAddTracker)
    }
    if (state.notSaved(tracker.id)) {
        TsuzukiText(
            stringResource(MR.strings.tsuzuki_tracking_not_saved, tracker.name),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            TsuzukiTheme.typography.footnote,
            TsuzukiTheme.colors.destructive,
        )
    }
    val statusLabel = stringResource(MR.strings.status)
    PullDownSubmenuItem(
        title = statusLabel,
        value = tracker.getStatus(track.status)?.let { stringResource(it) },
        onClick = {
            submenu?.activeSubmenu = SubmenuData(statusLabel) {
                tracker.getStatusList().forEach { status ->
                    PullDownSubmenuOption(
                        label = tracker.getStatus(status)?.let { stringResource(it) }.orEmpty(),
                        selected = status == state.linked.firstOrNull { it.tracker.id == tracker.id }?.track?.status,
                        onClick = {
                            submenu?.activeSubmenu = null
                            state.setStatus(item, status)
                        },
                    )
                }
            }
        },
    )
    val chapter = track.lastChapterRead.toInt()
    val chapterLabel = stringResource(MR.strings.tsuzuki_tracking_chapter)
    MenuControlRow(chapterLabel) {
        MenuStepper(
            value = chapter.toString(),
            label = chapterLabel,
            canStep = { chapter + it in 0..track.chapterLimit() },
            onStep = { state.setChapter(item, state.chapterNow(tracker, chapter) + it) },
            typing = MenuTyping(KeyboardType.Number, { track.typedChapter(it) != null }) { text -> track.typedChapter(text)?.let { state.setChapter(item, it) } },
            fieldModifier = keyboardRoom.field(),
        )
    }
    val scores = tracker.getScoreList()
    if (scores.isNotEmpty()) {
        val score = tracker.scoreIndex(track)
        val scoreLabel = stringResource(MR.strings.score)
        MenuControlRow(scoreLabel) {
            MenuStepper(
                value = if (score == 0) NoScore else scores[score],
                label = scoreLabel,
                typed = if (score == 0) "" else scores[score],
                canStep = { score + it in scores.indices },
                onStep = { state.setScore(item, (state.scoreNow(tracker, score) + it).coerceIn(scores.indices)) },
                typing = MenuTyping(KeyboardType.Decimal, { tracker.typedScore(it) != null }) { text -> tracker.typedScore(text)?.let { state.setScore(item, it) } }
                    .takeIf { tracker.typesScores() },
                fieldModifier = keyboardRoom.field(),
            )
        }
    }
    if (tracker.supportsReadingDates) {
        MenuLine()
        DateRow(stringResource(MR.strings.tsuzuki_tracking_started), track.startDate) { state.page = TrackingPage.Date(tracker.id, start = true) }
        DateRow(stringResource(MR.strings.tsuzuki_tracking_finished), track.finishDate) { state.page = TrackingPage.Date(tracker.id, start = false) }
    }
}

/** What was typed counts for the step that ends the typing. */
private fun TrackingMenuState.chapterNow(tracker: Tracker, shown: Int): Int =
    linked.firstOrNull { it.tracker.id == tracker.id }?.track?.lastChapterRead?.toInt() ?: shown

private fun TrackingMenuState.scoreNow(tracker: Tracker, shown: Int): Int =
    linked.firstOrNull { it.tracker.id == tracker.id }?.track?.let(tracker::scoreIndex) ?: shown

@Composable
private fun DateRow(label: String, millis: Long, onClick: () -> Unit) {
    val day = millis.toDay()
    MenuControlRow(label) {
        MenuValueButton(
            value = day?.let { dayWords(it) } ?: stringResource(MR.strings.tsuzuki_tracking_set_date),
            onClick = onClick,
            label = label,
            quiet = day == null,
        )
    }
}

/** 12 Oct, with its year when that is another one; or the way of writing dates that the reader chose for the app. */
@Composable
private fun dayWords(day: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale, day.year) {
        val chosen = Injekt.get<UiPreferences>().dateFormat().get()
        val shape = if (day.year == LocalDate.now().year) "dMMM" else "dMMMyyyy"
        if (chosen.isEmpty()) DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, shape), locale) else UiPreferences.dateFormat(chosen)
    }
    return formatter.format(day)
}

/** A day in three values. Nothing is saved before Save. */
@Composable
private fun DatePage(state: TrackingMenuState, item: TrackItem, start: Boolean, keyboardRoom: KeyboardRoom, onBack: () -> Unit) {
    val track = item.track!!
    val today = remember { LocalDate.now() }
    val range = track.dayRange(start, today)
    val kept = (if (start) track.startDate else track.finishDate).toDay()
    var day by remember { mutableStateOf((kept ?: today).coerceIn(range)) }
    MenuHeaderRow {
        MenuRoundButton(MenuSymbols.ChevronBack, stringResource(MR.strings.tsuzuki_back), onBack, filled = false)
        TsuzukiText(
            stringResource(if (start) MR.strings.tsuzuki_tracking_started else MR.strings.tsuzuki_tracking_finished),
            Modifier.weight(1f).padding(end = 16.dp),
            TsuzukiTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    @Composable
    fun Part(label: String, value: String, step: (LocalDate, Long) -> LocalDate, typed: ((Int) -> LocalDate?)? = null) {
        MenuControlRow(label) {
            MenuStepper(
                value = value,
                label = label,
                canStep = { step(day, it.toLong()).coerceIn(range) != day },
                onStep = { day = step(day, it.toLong()).coerceIn(range) },
                typing = typed?.let { type ->
                    val read = { text: String -> text.toIntOrNull()?.let(type)?.takeIf { it in range } }
                    MenuTyping(KeyboardType.Number, { read(it) != null }) { text -> read(text)?.let { day = it } }
                },
                fieldModifier = keyboardRoom.field(),
            )
        }
    }
    val locale: Locale = LocalConfiguration.current.locales[0]
    Part(stringResource(MR.strings.tsuzuki_tracking_day), day.dayOfMonth.toString(), LocalDate::plusDays) {
        if (it in 1..YearMonth.from(day).lengthOfMonth()) day.withDayOfMonth(it) else null
    }
    Part(stringResource(MR.strings.tsuzuki_tracking_month), day.month.getDisplayName(TextStyle.SHORT_STANDALONE, locale), LocalDate::plusMonths)
    Part(stringResource(MR.strings.tsuzuki_tracking_year), day.year.toString(), LocalDate::plusYears) {
        // A year alone may lead past the last day there is; that day is meant then.
        if (it in range.start.year..range.endInclusive.year) day.withYear(it).coerceIn(range) else null
    }
    MenuLine()
    PullDownMenuItem(
        stringResource(MR.strings.action_save),
        {
            state.setDate(item, start, day)
            onBack()
        },
        icon = MenuSymbols.Check,
    )
    if (kept != null) {
        PullDownMenuItem(
            stringResource(MR.strings.tsuzuki_tracking_remove_date),
            {
                state.setDate(item, start, null)
                onBack()
            },
            icon = MenuSymbols.NoDate,
            destructive = true,
        )
    }
}

@Composable
private fun TrackerLogo(tracker: Tracker, size: Dp) {
    Image(painterResource(tracker.getLogo()), contentDescription = null, modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)))
}

/** The first place of every score list. */
private const val NoScore = "-"
