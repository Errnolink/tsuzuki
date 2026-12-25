package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.feed.ReadingDates
import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The calendar of Blend's History: a way back to today only while another month is open. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DayHistoryTodayTest : RenderScenes() {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    /** Whatever leads back to today: one control at most. */
    private fun Window.todayButtons() = nodes().filter { "Back to today" in it.label() }
        .mapNotNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }.distinctBy { it.id }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `today is a button only while another month is open, and brings the month and the day back`() {
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        Window.configure(Look.Light)
        sql("DELETE FROM history", "history")
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, ${today.atStartOfDay(zone).toInstant().toEpochMilli()} + _id, 90000 FROM chapters WHERE _id BETWEEN 36 AND 41", "history")
        val lastMonth = today.minusMonths(1).withDayOfMonth(minOf(10, YearMonth.from(today.minusMonths(1)).lengthOfMonth()))
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, ${lastMonth.atStartOfDay(zone).toInstant().toEpochMilli()} + _id, 90000 FROM chapters WHERE _id BETWEEN 100 AND 102", "history")
        val locale = RuntimeEnvironment.getApplication().resources.configuration.locales[0]
        val monthName = YearMonth.from(today).format(DateTimeFormatter.ofPattern("MMMM", locale))
        val dates = ReadingDates(locale)
        val lastMonthName = dates.month(YearMonth.from(lastMonth), today)
        val dayName = dates.day(lastMonth, today)
        val twoBackName = dates.month(YearMonth.from(today).minusMonths(2), today)
        val weekday = today.format(DateTimeFormatter.ofPattern("EEEE", locale))

        val window = tab(HomeScreen.Tab.History)
        try {
            window.settleImages()
            assertTrue("today is the page", window.nodes().any { "Today" in it.label() })
            assertEquals("no button while today is the page", 0, window.todayButtons().size)
            assertTrue(window.tap("Today"))
            assertTrue("the month is open", window.nodes().any { monthName in it.label() })
            assertEquals("no button while this month is open", 0, window.todayButtons().size)

            assertTrue(window.tap("Previous month"))
            assertEquals("a button once another month is open", 1, window.todayButtons().size)
            val button = window.todayButtons().single().boundsInWindow
            val previous = window.bounds("Previous month")
            val next = window.bounds("Next month")
            assertTrue("between the arrows: $previous, $button, $next", button.left >= previous.right - 1 && button.right <= next.left + 1 && button.top == previous.top && button.bottom == previous.bottom)
            val feed = window.nodes().first { node -> node.config.getOrNull(SemanticsActions.OnClick)?.label == "Feed" && node.boundsInWindow.top < 120 * window.density }.boundsInWindow
            assertEquals("the feed is the end of the same pill: $next, $feed", next.right, feed.left, 1f)
            for (place in listOf(previous, button, next, feed)) assertTrue("a finger's room: $place", minOf(place.width, place.height) >= 48 * window.density - 1)
            val words = window.nodes().first { lastMonthName in it.label() }
            val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            words.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(laid)
            assertFalse("the month's name is whole", laid.single().isLineEllipsized(0))
            assertTrue("the month's own newest day follows", window.nodes().any { dayName in it.label() })
            assertTrue("with its chapters", window.nodes().any { node -> node.label().any { it.startsWith("Ch. ") } })

            window.nodes().single { "Back to today" in it.label() }

            // The finger is still where the arrow stood, and Today has come there.
            window.press(button.center); window.settle(20)
            assertEquals("after a pause it is Today", 0, window.todayButtons().size)
            assertTrue(window.tap("Previous month", settles = false)); window.settle(4)
            window.press(window.todayButtons().single().boundsInWindow.center); window.settle(20)
            assertEquals("a quick second tap pages on", 1, window.todayButtons().size)
            assertTrue(window.nodes().any { twoBackName in it.label() })
            assertTrue("a month without reading says so", window.nodes().any { "No chapters read that month." in it.label() })

            // Closing the month keeps the covers that stand under it.
            assertTrue(window.tap("Next month"))
            assertTrue(window.tap(lastMonthName))
            assertTrue("the day is the page: ${window.nodes().flatMap { it.label() }.take(8)}", window.nodes().any { dayName in it.label() } && window.nodes().none { "Next month" in it.label() })
            assertTrue(window.tap(dayName))
            window.press(window.todayButtons().single().boundsInWindow.center); window.settle(20)
            assertEquals("gone again once today is in view", 0, window.todayButtons().size)
            assertTrue("this month's name again", window.nodes().count { monthName in it.label() } >= 1)
            assertTrue("and today's day under the month", window.nodes().any { it.label().any { text -> text.startsWith(weekday) } })
        } finally {
            window.close()
        }

        // Large text: the name gives way in size, not in letters.
        Window.configure(Look.LargestText)
        val large = tab(HomeScreen.Tab.History)
        try {
            large.settleImages()
            assertTrue(large.tap("Today"))
            repeat(12) { back ->
                assertTrue(large.tap("Previous month"))
                val name = dates.month(YearMonth.from(today).minusMonths(back + 1L), today)
                val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                large.nodes().first { name in it.label() }.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(laid)
                assertFalse("$name is whole", laid.single().isLineEllipsized(0))
            }
        } finally {
            large.close()
        }
    }
}
