package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.errnolink.tsuzuki.ui.reader.ReadingSheetTag
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import java.time.LocalDate
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Turning the screen makes the activity again. The place in every list, and what is open, has to come back. */
class TurnedScreenTest : RenderScenes() {
    @Before
    fun blend() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Injekt.get<ReaderPreferences>().defaultReadingMode().delete()
        Window.configure(Look.Light)
    }

    private fun Window.width() = activity.window.decorView.width.toFloat()
    private fun Window.height() = activity.window.decorView.height.toFloat()

    /** Whether something with this name is on the screen, not only composed beyond its edge. */
    private fun Window.shows(label: String) = nodes().any { node ->
        val at = node.boundsInWindow
        !at.isEmpty && at.top < height() && at.bottom > 0f && at.left < width() && node.label().any { it == label || it.startsWith("$label,") }
    }

    private fun Window.titlesOnScreen() = SampleTitles.map { it.title }.filter { shows(it) }

    @Test
    fun `the library keeps its category and its place`() {
        val window = Window.home()
        try {
            window.settleImages()
            val first = window.titlesOnScreen().toSet()
            window.scroll()
            window.settle(20)
            val scrolled = window.titlesOnScreen().toSet()
            assertTrue("The page did not scroll", scrolled != first)
            window.turn(Look.Light, Room.Landscape)
            val turned = window.titlesOnScreen().toSet()
            assertTrue("$scrolled became $turned", turned.any { it in scrolled - first })
            assertTrue(window.shows("Reading"))
        } finally {
            window.close()
        }
    }

    @Test
    fun `an open title in Feed stays open with Read in view`() {
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("UPDATE mangas SET date_added = 1", "mangas")
        sql(
            """UPDATE chapters SET date_fetch = CASE
            WHEN manga_id = 1 AND chapter_number >= 42 THEN $midnight + 3
            WHEN manga_id = 2 AND chapter_number >= 111 THEN $midnight + 2
            ELSE 0 END""",
            "chapters",
        )
        val window = tab(HomeScreen.Tab.Updates)
        try {
            window.settleImages()
            check(window.tap(SampleTitles[0].title))
            window.settle(20)
            for (room in listOf(Room.Landscape, Room.TabletLandscape, Room.Phone)) {
                window.turn(Look.Light, room)
                val read = window.nodes().first { node -> node.label().any { it.startsWith("Read") || it.startsWith("Continue") } }.boundsInWindow
                assertTrue("$room: Read ends at ${read.bottom} of ${window.height()}", !read.isEmpty && read.bottom <= window.height())
            }
        } finally {
            window.close()
        }
    }

    @Test
    fun `an open search keeps its words`() {
        val window = tab(HomeScreen.Tab.Updates)
        try {
            fun field() = window.nodes().firstOrNull { it.config.getOrNull(SemanticsActions.SetText) != null }
            check(window.tapStart("Search"))
            window.settle(20)
            field()!!.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("river"))
            window.settle(20)
            window.turn(Look.Light, Room.Landscape)
            assertEquals("river", field()?.config?.getOrNull(SemanticsProperties.EditableText)?.text)
        } finally {
            window.close()
        }
    }

    @Test
    fun `the chapters keep their place between one pane and two`() {
        val window = screen(MangaScreen(2))
        try {
            window.settleImages()
            window.scroll()
            window.scroll()
            window.settle(20)
            fun chapters() = window.nodes().filter { it.boundsInWindow.let { at -> !at.isEmpty && at.top > window.height() * 0.2f && at.top < window.height() } }
                .flatMap { it.label() }.mapNotNull { Regex("^Ch\\. (\\d+)").find(it)?.groupValues?.get(1)?.toInt() }.toSet()
            val before = chapters()
            assertTrue("The chapters did not scroll: $before", before.isNotEmpty() && 112 !in before)
            window.turn(Look.Light, Room.Landscape)
            assertTrue("$before became ${chapters()}", chapters().any { it in before })
            window.turn(Look.Light, Room.Phone)
            assertTrue("$before became ${chapters()}", chapters().any { it in before })
        } finally {
            window.close()
        }
    }

    @Test
    fun `the reading sheet comes back on its page beside the reader's page`() {
        Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        val window = reader(2, 98)
        try {
            window.settleImages()
            check(window.tap("Settings"))
            window.settle(40)
            check(window.tap("More options"))
            window.settle(40)
            window.turn(Look.Light, Room.TabletLandscape)
            window.settle(40)
            val sheet = window.nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == ReadingSheetTag }.boundsInWindow
            assertTrue("Still one level down", window.nodes().none { node -> node.label().any { it == "Right to left" } })
            assertTrue("The sheet stands at the side: $sheet", sheet.left > window.width() * 0.6f)
            assertTrue("The sheet is whole: $sheet", sheet.bottom <= window.height() && sheet.right <= window.width())
            fun button(name: String) = window.nodes().first { node -> node.label().any { it == name } && node.config.getOrNull(SemanticsProperties.Selected) != null }
            assertEquals("Its button still says so", true to false, button("Settings").config[SemanticsProperties.Selected] to button("Chapters").config[SemanticsProperties.Selected])
            val density = window.activity.resources.displayMetrics.density
            assertEquals("and has the shape of an open one", 76f * density, button("Settings").boundsInWindow.width, 1.5f)
            assertTrue("clear of the sheet", button("Settings").boundsInWindow.right < sheet.left)
        } finally {
            window.close()
        }
    }
}
