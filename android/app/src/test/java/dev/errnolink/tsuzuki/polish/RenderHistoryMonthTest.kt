package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** History with another month open: Today between the arrows and that month's newest day below. */
class RenderHistoryMonthTest : RenderScenes() {
    private val today = LocalDate.now()

    private fun seed(day: LocalDate, first: Int, count: Int) {
        val time = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND ${first + count - 1}", "history")
    }

    private fun month(back: Int): Window = tab(HomeScreen.Tab.History).apply {
        check(tap("Today")) { "The title opens the month" }
        repeat(back) { check(tap("Previous month")) }
    }

    @Test fun months() {
        sql("DELETE FROM history", "history")
        for (ago in 2..24) if (ago % 4 != 0) seed(today.minusDays(ago.toLong()), 400 + ago * 16, 1 + ago % 13)
        seed(today, 36, 6)
        val last = YearMonth.from(today).minusMonths(1).atEndOfMonth()
        for (day in 0..28) if (day % 5 != 3) seed(last.minusDays(day.toLong()), 1000 + day * 16, 1 + (day * 7) % 13)
        seed(last, 30, 2)
        seed(last, 110, 1)
        seed(last, 165, 3)
        // The year before, and a month in between with a long name.
        seed(last.minusMonths(11), 170, 2)
        seed(last.minusMonths(2), 230, 2)
        render(listOf(
            Scene("month-this", LightDark) { month(0) },
            Scene("month-other", listOf(Look.Light, Look.Dark, Look.LargestText)) { month(1) },
            Scene("month-long-name", Light) { month(3) },
            Scene("month-other-year", Light) { month(12) },
            Scene("month-empty", Light) { month(5) },
            Scene("month-2x", LightDark) { RuntimeEnvironment.setFontScale(2f); month(1) },
            Scene("month-rtl", Light) { RuntimeEnvironment.setQualifiers("+ar-ldrtl"); tabRtl() },
            Scene("month-swap", Light) {
                month(0).apply {
                    tap("Previous month", settles = false)
                    repeat(6) { frame -> repeat(3) { frame() }; save(File(System.getProperty("polish.out"), "motion/month-$frame.png")) }
                }
            },
        ))
    }

    /** In Arabic the controls have other names, so they are found by what they do. */
    private fun tabRtl(): Window = tab(HomeScreen.Tab.History).apply {
        val names = app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration))
        fun say(id: dev.icerock.moko.resources.StringResource) = names.getString(id.resourceId)
        check(tap(say(tachiyomi.i18n.MR.strings.relative_time_today))) { "The title opens the month" }
        check(tap(say(tachiyomi.i18n.MR.strings.tsuzuki_calendar_previous)))
    }
}
