package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Test
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RenderDayHistoryTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    @Test fun calendar() {
        val today = LocalDate.now()
        val pref = Injekt.get<LibraryPreferences>().portraitColumns()
        val previous = pref.get()
        pref.set(2)
        fun seedDay(day: LocalDate, first: Int, count: Int) {
            val time = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND ${first + count - 1}", "history")
        }
        try {
            sql("DELETE FROM history", "history")
            for (ago in 2..24) if (ago % 4 != 0) seedDay(today.minusDays(ago.toLong()), 400 + ago * 16, 1 + ago % 13)
            seedDay(today.minusDays(1), 30, 6)
            seedDay(today.minusDays(1), 100, 3)
            seedDay(today, 36, 6)
            seedDay(today, 110, 1)
            seedDay(today, 165, 3)
            seedDay(today, 200, 1)
            seedDay(today, 203, 1)
            render(listOf(
                Scene("day-today", looks) { tab(HomeScreen.Tab.History) },
                Scene("day-month", looks) { tab(HomeScreen.Tab.History).apply { check(tap("Today")) } },
                Scene("day-past", looks) {
                    val time = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    sql("DELETE FROM history WHERE last_read >= $time", "history")
                    tab(HomeScreen.Tab.History)
                },
                Scene("day-history-empty", looks) {
                    sql("DELETE FROM history", "history")
                    tab(HomeScreen.Tab.History)
                },
            ))
        } finally {
            pref.set(previous)
        }
    }
}
