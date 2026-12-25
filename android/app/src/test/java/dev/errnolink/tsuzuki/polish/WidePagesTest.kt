package dev.errnolink.tsuzuki.polish

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.After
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

/** History, Browse, search and a title where the window is wide or low. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WidePagesTest : RenderScenes() {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()
    private var open: Window? = null

    @After
    fun reset() {
        open?.close()
    }

    private fun page(room: Room, look: Look = Look.Light, window: () -> Window): Window {
        open?.close()
        Window.configure(look, room)
        return window().also { open = it; it.settleImages() }
    }

    private fun Window.texts() = nodes().flatMap { it.label() }
    private fun Window.node(word: String): SemanticsNode = nodes().first { word in it.label() }

    private fun read(day: LocalDate, first: Int, count: Int) {
        val time = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND ${first + count - 1}", "history")
    }

    @Test
    fun `history on a wide window has the month beside the day and goes on with the days before`() {
        val today = LocalDate.now()
        sql("DELETE FROM history", "history")
        read(today, 36, 6)
        read(today.minusDays(1), 110, 1)
        read(today.minusDays(3), 165, 2)
        val locale = RuntimeEnvironment.getApplication().resources.configuration.locales[0]
        fun name(day: LocalDate) = if (YearMonth.from(day) == YearMonth.from(today)) "${day.format(DateTimeFormatter.ofPattern("EEEE", locale))} ${day.dayOfMonth}" else null
        fun Window.weekdays() = listOf(today, today.minusDays(1), today.minusDays(3)).mapNotNull { day ->
            // How a locale orders weekday and number is not the point here.
            name(day)?.let { nodes().firstOrNull { node -> node.label().any { text -> it.split(' ').all(text::contains) && "," !in text } } }?.let { day to it }
        }
        page(Room.Tablet) { tab(HomeScreen.Tab.History) }.apply {
            assertTrue("the month is open", "Previous month" in texts())
            val days = weekdays()
            assertTrue("$days", days.isNotEmpty())
            assertEquals("newest day first", days.map { it.second.boundsInWindow.top }.sorted(), days.map { it.second.boundsInWindow.top })
            assertTrue("covers of all three days", pictures().count { it.height > 80 * density } >= 3)
            assertTrue("beside the month", days.all { it.second.boundsInWindow.left > 350 * density })

            turn(Look.Light, Room.Phone); settle(20)
            assertFalse("a phone's page starts with its covers", "Previous month" in texts())
            turn(Look.Light, Room.Tablet); settle(20)
            assertTrue("and the month is back", "Previous month" in texts())

            turn(Look.Light, Room.SplitHalf); settle(20)
            assertTrue("half a window still has room for both", "Previous month" in texts())
            assertTrue("and the days before follow", pictures().size >= 3)
            turn(Look.Light, Room.SplitThird); settle(20)
            assertFalse("no room for it beside covers of a useful size", "Previous month" in texts())
            turn(Look.Light, Room.Tablet); settle(20)

            val month = today.format(DateTimeFormatter.ofPattern("MMMM", locale))
            check(tap(month)); settle(20)
            assertFalse("the arrow closes it", "Previous month" in texts())
            turn(Look.Light, Room.TabletLandscape); settle(20)
            assertFalse("and it stays closed", "Previous month" in texts())
        }
    }

    @Test
    fun `back leaves history on a wide window at once`() {
        val today = LocalDate.now()
        sql("DELETE FROM history", "history")
        read(today, 36, 6)
        page(Room.Tablet) { tab(HomeScreen.Tab.History) }.apply {
            assertTrue("Previous month" in texts())
            (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(40)
            assertFalse("not spent on the month", "Previous month" in texts())
            assertFalse("History is gone", "Today" in texts() && nodes().none { "Library" in it.label() })
        }
    }

    @Test
    fun `the options of a source open at its icon on a wide window, and in a sheet on a phone`() {
        app.showSources(4)
        for (room in listOf(Room.Tablet, Room.TabletLandscape, Room.Landscape)) page(room) { tab(HomeScreen.Tab.Browse()) }.apply {
            // On a low window the icons begin under its edge; here half of one is seen, which is the hardest place.
            if (room == Room.Landscape) scrollPage(80f)
            val icon = node("Harbor Comics").boundsInWindow
            check(hold("Harbor Comics")); settle(20)
            val rows = listOf("Latest", "Add to favourites", "Extension info", "Disable").map { word -> nodes().last { word in it.label() }.boundsInWindow }
            assertTrue("$room: beside the icon at $icon, not at ${rows.first()}", rows.first().left < icon.right + 60 * density)
            assertTrue("$room: all in the window: $rows", rows.all { it.top >= 0 && it.bottom <= room.height * density && it.height > 10 })
            assertTrue("$room: says whose it is", nodes().count { "Harbor Comics" in it.label() } >= 2)
            check(tap("Add to favourites")); settle(20)
            assertFalse("$room: closed", "Extension info" in texts())
            assertTrue("$room: a favourite now", "Favourites" in texts())
            check(hold("Harbor Comics")); settle(20)
            check(tap("Remove from favourites")); settle(20)
        }
        page(Room.Phone) { tab(HomeScreen.Tab.Browse()) }.apply {
            check(hold("Harbor Comics")); settle(20)
val row = generateSequence(nodes().last { "Latest" in it.label() }) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertTrue("a phone has the sheet: ${row.size}", row.size.width > 320 * density)
        }
    }

    /** The largest step of one colour channel in the menu's ground, in a strip beside its words from its name to its last row. */
    private fun Window.unevenness(): Int {
        val title = nodes().last { "Harbor Comics" in it.label() }.boundsInWindow
        val last = nodes().last { "Disable" in it.label() }.boundsInWindow
        val file = File.createTempFile("menu", ".png")
        save(file)
        val picture = BitmapFactory.decodeFile(file.path).also { file.delete() }
        val from = (title.left + 200 * density).toInt()
        val pixels = (from until from + (24 * density).toInt() step 4).flatMap { x -> (title.top.toInt()..last.bottom.toInt() step 4).map { y -> picture.getPixel(x, y) } }
        return listOf(16, 8, 0).maxOf { shift -> pixels.maxOf { it shr shift and 255 } - pixels.minOf { it shr shift and 255 } }
    }

    @Test
    fun `the words of a source's menu stand on one even tone`() {
        app.showSources(4)
        for (room in listOf(Room.Tablet, Room.Foldable, Room.Landscape)) for (look in listOf(Look.Light, Look.Dark)) page(room, look) { tab(HomeScreen.Tab.Browse()) }.apply {
            check(hold("Harbor Comics")); settle(20)
            val step = unevenness()
            println("NOTE menu ground $room $look: $step")
            assertTrue("$room $look: the page shows through by $step of 255", step <= 5)
        }
    }

    @Test
    fun `rows of a source's menu stay one line with large text`() {
        app.showSources(4)
        page(Room.Tablet, Look.LargestText) { tab(HomeScreen.Tab.Browse()) }.apply {
            check(hold("Harbor Comics")); settle(20); check(tap("Add to favourites")); settle(20)
            check(hold("Harbor Comics")); settle(20)
            val (long, short) = listOf("Remove from favourites", "Disable").map { word -> nodes().last { word in it.label() }.boundsInWindow }
            assertEquals("$long", short.height, long.height, 2f)
            check(tap("Remove from favourites")); settle(20)
        }
    }

    @Test
    fun `chapters of a wide page are one line with the date at the end`() {
        fun Window.row(): Pair<SemanticsNode, SemanticsNode> = nodes().first { node -> node.label().any { it.startsWith("Ch. 111") } } to node("15 Dec".takeIf { it in texts() } ?: texts().first { it.matches(Regex("\\d+ [A-Z][a-z]{2}|[A-Z][a-z]{2} \\d+")) })
        page(Room.Tablet) { screen(MangaScreen(2)) }.apply {
            val (name, date) = row()
            assertEquals("one line", name.boundsInWindow.center.y, date.boundsInWindow.center.y, 3 * density)
            assertTrue("at the end", date.boundsInWindow.right > (Room.Tablet.width - 90) * density)
        }
        for (room in listOf(Room.Phone, Room.Landscape)) page(room) { screen(MangaScreen(2)) }.apply {
            if (room == Room.Phone) { scroll(); settle(10) }
            val (name, date) = row()
            assertTrue("$room: the date under the name", date.boundsInWindow.left < name.boundsInWindow.left + 4 * density)
        }
    }

    @Test
    fun `the story follows the facts of a title at once`() {
        page(Room.Tablet) { screen(MangaScreen(2)) }.apply {
            val source = nodes().first { node -> node.label().any { it.startsWith("Harbor Comics") } }.boundsInWindow
            val story = nodes().first { node -> node.label().any { it.startsWith("Maps in the Archive") } }.boundsInWindow
            val more = nodes().first { node -> node.label().any { it.startsWith("Continue") } }.boundsInWindow
            assertTrue("$source then $story", story.top - source.bottom in 0f..24 * density)
            assertTrue("then $more", more.top >= story.bottom)
        }
    }

    @Test
    fun `the source of a title stays one line where the pane is narrow and the text large`() {
        page(Room.Landscape, Look.LargestText) { screen(MangaScreen(2)) }.apply {
            val source = nodes().first { node -> node.label().any { it.startsWith("Harbor Comics") } }.boundsInWindow
            assertTrue("$source", source.height < 32 * density)
        }
    }

    @Test
    fun `a long source name leaves its count whole`() {
        page(Room.SplitThird) { screen(GlobalSearchScreen("river")) }.apply {
            val counts = nodes().filter { node -> node.label().any { it.endsWith("9 results") } && node.size.height > 0 }
            assertTrue("$counts", counts.isNotEmpty())
            counts.forEach { assertTrue("${it.size}", it.size.height < 24 * density) }
        }
    }

    @Test
    fun `covers of a source's start page run to the edge of the window`() {
        page(Room.TabletLandscape) { screen(SourceFeedScreen(app.sources.first().id)) }.apply {
            assertTrue(pictures().maxOf { it.right } > (Room.TabletLandscape.width - 40) * density)
        }
    }

    @Test
    fun `covers of a source begin each row at the first column`() {
        for (room in listOf(Room.Tablet, Room.TabletLandscape, Room.Foldable)) page(room) { screen(BrowseSourceScreen(app.sources.first().id, null)) }.apply {
            val covers = pictures()
            val row = covers.minOf { it.top }
            val below = covers.filter { it.top > row + 20 * density }
            if (below.isNotEmpty()) assertEquals("$room", covers.minOf { it.left }, below.minOf { it.left }, 1f)
        }
    }

    @Test
    fun `library covers grow with the text on a wide window and not on a phone`() {
        fun cover(room: Room, look: Look) = page(room, look) { tab(HomeScreen.Tab.Library()) }.run { pictures().maxOf { it.width } }
        assertTrue(cover(Room.Tablet, Look.LargestText) > cover(Room.Tablet, Look.Light) * 1.1f)
        assertEquals(cover(Room.Phone, Look.Light), cover(Room.Phone, Look.LargestText), 1f)
    }
}
