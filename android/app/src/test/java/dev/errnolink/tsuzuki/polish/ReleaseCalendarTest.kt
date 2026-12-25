package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.feed.ReadingDates
import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** Titles of the sample library that are expected so many days from now: today three, tomorrow two, and so on. */
internal val SampleReleases = mapOf(0 to listOf(1, 2, 3), 1 to listOf(4, 5), 2 to listOf(6, 7, 8, 9), 5 to listOf(10), 7 to listOf(11), 12 to listOf(12))

internal fun expectReleases(releases: Map<Int, List<Int>> = SampleReleases) {
    sql("UPDATE mangas SET next_update = 0", "mangas")
    releases.forEach { (day, titles) ->
        val noon = LocalDate.now().plusDays(day.toLong()).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("UPDATE mangas SET status = 1, favorite = 1, next_update = $noon + _id WHERE _id IN (${titles.joinToString()})", "mangas")
    }
}

/** Taps the name of the Feed, not the tab that is called the same. */
internal fun Window.openFeedMenu(settles: Boolean = true) {
    val name = nodes().first { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Filter" && it.boundsInWindow.left < 100 * density }
    name.config[SemanticsActions.OnClick].action!!.invoke()
    if (settles) settle(30)
}

/** The Feed's menu and the release calendar it opens, in Blend. */
class ReleaseCalendarTest : RenderScenes() {

    private fun Window.control(name: String): SemanticsNode? = nodes().asReversed().filter { name in it.label() }
        .firstNotNullOfOrNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }

    /** What the Feed holds stays there under the calendar. */
    private var beneath = emptySet<Int>()

    private fun Window.has(text: String) = nodes().any { it.id !in beneath && text in it.label() && !it.boundsInWindow.isEmpty }

    private fun Window.top(text: String) = nodes().filter { text in it.label() }.minOf { it.boundsInWindow.top }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the menu keeps the name in sight and opens a calendar that pages, picks and comes back`() {
        Window.configure(Look.Light)
        feedDays()
        expectReleases()
        val today = LocalDate.now()
        val dates = ReadingDates(RuntimeEnvironment.getApplication().resources.configuration.locales[0])
        val month = YearMonth.from(today)
        val window = tab(HomeScreen.Tab.Updates)
        try {
            window.settleImages()
            window.openFeedMenu()
            val rows = listOf("All", "Library", "Unread", "Mark all read", "Release calendar")
            val density = window.density
            assertTrue("every row is there", rows.all { window.has(it) })
            assertFalse("a pull refreshes", window.has("Refresh"))
            val starts = rows.map { name -> window.words { it == name }.last().left }
            assertTrue("all words begin on one line: $starts", starts.all { abs(it - starts[0]) < 1f })
            val name = window.words { it == "Feed" }.minBy { it.bottom }
            assertTrue("the name stays above its menu", window.words { it == "All" }.last().bottom > name.bottom + 20 * density)
            assertTrue(rows.all { window.control(it)!!.boundsInWindow.height >= 44 * density - 1f })
            val all = window.control("All")!!
            assertEquals(true, all.config.getOrNull(SemanticsProperties.Selected))
            assertEquals(Role.RadioButton, all.config.getOrNull(SemanticsProperties.Role))
            beneath = window.nodes().map { it.id }.toSet()
            check(window.tap("Release calendar", opensScreen = true))
            window.settle(20)

            assertTrue("the month is the name of the page", window.has(dates.month(month, today)))
            assertFalse(window.has("Back to today"))
            assertTrue("today's titles come first", window.has(SampleTitles[0].title) && window.has("Today"))

            val full = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.getDefault())
            val picked = today.plusDays(2)
            if (YearMonth.from(picked) == month) {
                val place = window.top(dates.month(month, today))
                check(window.tap("${picked.format(full)}, 4 expected releases"))
                assertFalse("earlier days make way", window.has(SampleTitles[0].title))
                assertTrue(window.has(SampleTitles[5].title))
                assertEquals("the month stays in place", place, window.top(dates.month(month, today)), 1f)
            }

            check(window.tap("Next month"))
            assertTrue("a second page goes on from the first", window.tap("Next month"))
            assertTrue(window.has(dates.month(month.plusMonths(2), today)))
            assertTrue(window.has("No releases expected that month."))
            check(window.tap("Back to today"))
            assertTrue(window.has(dates.month(month, today)) && window.has(SampleTitles[0].title))
            assertFalse(window.has("Back to today"))

            check(window.tap("More actions"))
            assertTrue(window.has("Titles to update") && window.has("Upcoming Guide"))
            assertFalse(window.has("Selected"))
            check(window.tap("Titles to update"))
            check(window.tap("More actions"))
            assertTrue("the menu ticks what is shown", window.has("Selected"))
            check(window.tap("Titles to update"))
            assertTrue(window.has(SampleTitles[0].title))
        } finally {
            window.close()
        }
    }
}
