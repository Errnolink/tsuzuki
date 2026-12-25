package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import java.time.LocalDate
import android.text.format.DateFormat
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.time.format.DateTimeFormatter
import java.time.YearMonth
import java.util.Locale
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

internal class ReadingDates(private val locale: Locale) {
    private fun pattern(skeleton: String) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    private val day by lazy { pattern("EMMMd") }
    private val yearDay by lazy { pattern("yEMMMd") }
    private val month by lazy { pattern("MMMM") }
    private val yearMonth by lazy { pattern("yMMMM") }
    private val weekday by lazy { pattern("EEEEd") }

    fun day(date: LocalDate, today: LocalDate) = date.format(if (date.year == today.year) day else yearDay)
    fun month(date: YearMonth, today: LocalDate) = date.format(if (date.year == today.year) month else yearMonth)
    fun weekday(date: LocalDate) = date.format(weekday)
}

@Composable
internal fun feedDayText(day: LocalDate, today: LocalDate = LocalDate.now()): String {
    return when (day) {
        today -> stringResource(MR.strings.relative_time_today)
        today.minusDays(1) -> stringResource(MR.strings.tsuzuki_yesterday)
        else -> {
            val locale = LocalConfiguration.current.locales[0]
            remember(locale, day, today.year) { ReadingDates(locale).day(day, today) }
        }
    }
}

