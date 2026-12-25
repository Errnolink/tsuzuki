package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Test
import org.robolectric.RuntimeEnvironment

private val Rooms = listOf(Look.Light, Look.Dark, Look.LargestText)
private val Both = listOf(Look.Light, Look.Dark)

/** The days of the sample with something to choose on each: one title today with several chapters, one yesterday. */
private fun days() {
    feedDays()
    sql("DELETE FROM history", "history")
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    fun rows(day: LocalDate, manga: Long, numbers: List<Int>) = numbers.joinToString(",") { number ->
        "((SELECT _id FROM chapters WHERE manga_id = $manga AND chapter_number = $number), ${day.atStartOfDay(zone).toInstant().toEpochMilli() + manga * 10 + number}, 90000)"
    }
    sql(
        "INSERT INTO history(chapter_id, last_read, time_read) VALUES " +
            rows(today, 1, listOf(41, 40, 39)) + "," + rows(today, 2, listOf(110, 109)) + "," + rows(today, 3, listOf(27, 26)) + "," + rows(today.minusDays(1), 4, listOf(59)),
        "history",
    )
}

private fun Window.start(title: String, vararg others: String) {
    withPopups = true
    settleImages()
    check(hold(title)) { nodes().flatMap { it.label() }.distinct() }
    others.forEach { check(tap(it)) { it } }
    settle(30)
}

/** Choosing several items in Blend's Feed. */
class RenderBlendSelectionFeedTest : RenderScenes() {
    private fun feed() = tab(HomeScreen.Tab.Updates).apply { await("the days") { nodes().any { "Today" in it.label() } } }

    private fun titles(vararg others: String) = feed().apply { start(SampleTitles[0].title, *others) }

    @Test fun covers() {
        feedDays()
        render(listOf(
            Scene("select-feed", Rooms) { titles(SampleTitles[2].title) },
            Scene("select-feed-menu", Both) { titles(SampleTitles[2].title).apply { check(tap("More actions")); settle(30) } },
            Scene("select-feed-rtl", listOf(Look.Dark)) {
                RuntimeEnvironment.setQualifiers("+ldrtl")
                feed().apply { withPopups = true; settleImages(); check(hold(SampleTitles[0].title)); settle(30) }
            },
        ))
    }

    @Test fun chapterRow() {
        feedDays()
        render(listOf(
            Scene("select-feed-row", Rooms) {
                feed().apply {
                    withPopups = true
                    settleImages()
                    check(tap(SampleTitles[0].title))
                    settle(40)
                    check(hold("Ch. 44"))
                    settle(30)
                }
            },
        ))
    }
}

/** Choosing several entries in Blend's History. */
class RenderBlendSelectionHistoryTest : RenderScenes() {
    @Test fun covers() {
        days()
        render(listOf(
            Scene("select-history", Rooms) { tab(HomeScreen.Tab.History).apply { start(SampleTitles[1].title) } },
            Scene("select-history-rtl", listOf(Look.Dark)) {
                RuntimeEnvironment.setQualifiers("+ldrtl")
                tab(HomeScreen.Tab.History).apply { withPopups = true; settleImages(); check(hold(SampleTitles[0].title)); settle(30) }
            },
            Scene("select-history-question", Both) {
                tab(HomeScreen.Tab.History).apply {
                    start(SampleTitles[1].title)
                    check(tap("Remove"))
                    inDialog = true
                    settle(30)
                }
            },
        ))
    }
}
