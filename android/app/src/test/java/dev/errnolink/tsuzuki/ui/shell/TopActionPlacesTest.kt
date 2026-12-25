package dev.errnolink.tsuzuki.ui.shell

import dev.errnolink.tsuzuki.designsystem.ChevronLeft
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TopActionPlacesTest {
    private fun action(label: String, inserted: Boolean = false) = ShellTopAction(label, TsuzukiIcons.ChevronLeft, {}, inserted = inserted)

    private fun places(from: List<ShellTopAction>, to: List<ShellTopAction>) = topActionPlaces(from, to).map { (a, b) -> a?.label to b?.label }

    private val arrows = listOf(action("back"), action("on"))
    private val withToday = listOf(action("back"), action("today", inserted = true), action("on"))

    @Test
    fun `an inserted action opens a place between the others, both ways`() {
        assertEquals(listOf("back" to "back", null to "today", "on" to "on"), places(arrows, withToday))
        assertEquals(listOf("back" to "back", "today" to null, "on" to "on"), places(withToday, arrows))
        assertEquals(listOf("back" to "back", "today" to "today", "on" to "on"), places(withToday, withToday))
    }

    @Test
    fun `the month's actions open around the feed, which stays`() {
        val feed = action("feed")
        val month = listOf(action("back", inserted = true), action("on", inserted = true), feed)
        val away = listOf(action("back", inserted = true), action("today", inserted = true), action("on", inserted = true), feed)
        assertEquals(listOf(null to "back", null to "on", "feed" to "feed"), places(listOf(feed), month))
        assertEquals(listOf("back" to "back", null to "today", "on" to "on", "feed" to "feed"), places(month, away))
        assertEquals(listOf("back" to null, "today" to null, "on" to null, "feed" to "feed"), places(away, listOf(feed)))
    }

    @Test
    fun `other lists still meet by their order`() {
        assertEquals(listOf("a" to "b", null to "c"), places(listOf(action("a")), listOf(action("b"), action("c"))))
        assertEquals(listOf(null to "back", null to "today", null to "on"), places(emptyList(), withToday))
    }
}
