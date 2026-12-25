package dev.errnolink.tsuzuki.polish

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.NavigationStyle
import eu.kanade.domain.ui.model.TabletUiMode
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
abstract class TopNavigationRoom {
    internal val ui get() = Injekt.get<UiPreferences>()
    private var current: Window? = null

    private fun close() { current?.close(); current = null }

    @After
    fun reset() {
        close()
        ui.navigationStyle().delete()
        RuntimeEnvironment.setFontScale(1f)
        // A language set for one test is not the next test's: its digits and its direction would give them other words.
        RuntimeEnvironment.setQualifiers("+en-rUS-ldltr")
    }

    internal fun home(room: Room, look: Look = Look.Light, qualifiers: String? = null, fontScale: Float? = null): Window {
        close()
        Window.configure(look, room)
        qualifiers?.let(RuntimeEnvironment::setQualifiers)
        fontScale?.let(RuntimeEnvironment::setFontScale)
        return Window.home().apply { current = this; settle(20); settleImages() }
    }

    internal fun SemanticsNode.name() = generateSequence(listOf(this)) { nodes -> nodes.flatMap { it.children }.ifEmpty { null } }
        .flatten().flatMap { it.label() }.toList()

    internal fun Window.x(node: SemanticsNode) = node.positionInWindow.x / density
    internal fun Window.y(node: SemanticsNode) = node.positionInWindow.y / density

    /** The tabs and the search button of the header, from the left. */
    internal fun Window.bar(): List<SemanticsNode> {
        val tabs = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && y(it) < 90 && it.size.width > 0 && it.config.getOrNull(SemanticsActions.OnClick) != null }
        val end = tabs.maxOfOrNull { it.boundsInWindow.right } ?: return emptyList()
        val start = tabs.minOf { it.boundsInWindow.left }
        val search = nodes().filter {
            it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Role) == Role.Button && y(it) < 90 && it.size.width <= 64 * density &&
                (it.boundsInWindow.left in end..end + 24 * density || it.boundsInWindow.right in start - 24 * density..start)
        }
        return (tabs + search).distinctBy { it.id }.sortedBy { x(it) }
    }

    internal fun Window.selected() = bar().first { it.config.getOrNull(SemanticsProperties.Selected) == true }.name().first()

    internal fun Window.checkBar(room: Room, expected: List<String>) {
        val place = "$room, text ${activity.resources.configuration.fontScale}"
        val bar = bar()
        assertEquals("$place: one name for each control, in order", expected, bar.map { it.name().first() })
        val scale = density
        bar.forEach {
            assertTrue("$place: ${it.name()} is ${it.size.width / scale} x ${it.size.height / scale} dp", it.size.height / scale >= 39.9f && it.size.width / scale >= 47.9f)
        }
        bar.zipWithNext { a, b -> assertTrue("$place: ${a.name()} and ${b.name()} overlap", a.boundsInWindow.right <= b.boundsInWindow.left + 1f) }
        assertTrue("$place: under the status bar", y(bar.first()) >= room.status - 0.6f)
        val left = bar.first().boundsInWindow.left / scale - 4f
        val right = bar.last().boundsInWindow.right / scale
        assertEquals("$place: in the middle", (room.width + room.notch) / 2f, (left + right) / 2f, 13f)
        // Nothing else in the header lies under the bar.
        val ids = bar.map { it.id }.toSet()
        nodes().filter { node ->
            y(node) in 0f..60f && node.size.height / scale in 8f..70f && node.size.width > 0 &&
                (node.config.getOrNull(SemanticsActions.OnClick) != null || node.config.getOrNull(SemanticsProperties.Text) != null) &&
                // The bar draws its names once more under its lens, hidden from readers and fingers.
                generateSequence(node) { it.parent }.none { it.id in ids || it.config.contains(SemanticsProperties.InvisibleToUser) } && generateSequence(listOf(node)) { list -> list.flatMap { it.children }.ifEmpty { null } }.flatten().none { it.id in ids }
        }.forEach {
            val area = it.boundsInWindow
            assertTrue("$place: ${it.name()} at ${area.left / scale}..${area.right / scale} meets the bar at $left..$right", area.right / scale <= left + 0.6f || area.left / scale >= right - 0.6f)
        }
        barTexts(place)
        assertEquals("$place: one tab is selected", 1, bar.count { it.config.getOrNull(SemanticsProperties.Selected) == true })
    }

    /** No name in the bar that is shown is cut off or ends in dots. */
    internal fun Window.barTexts(place: String) = bar().forEach { control ->
        fun texts(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::texts)
        texts(control).filter { it.boundsInWindow.width > 1f }.forEach { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            results.forEach {
                assertTrue("$place: ${it.layoutInput.text} is cut off", !it.multiParagraph.didExceedMaxLines && it.lineCount == 1 && !it.isLineEllipsized(0))
                // Either whole or not there at all: a hidden name lies wholly past the end of its circle.
                val visible = node.boundsInWindow.width
                assertTrue("$place: ${it.layoutInput.text} shows $visible of ${it.size.width}", visible >= it.size.width - 2f || control.size.width / density < 49f)
            }
        }
    }

    /** The line just under the icons: only the mark is in it. */
    internal fun Window.markStrip(): IntArray {
        val file = File.createTempFile("rail", ".png")
        save(file)
        val picture = BitmapFactory.decodeFile(file.path).also { file.delete() }
        val area = bar().map { it.boundsInWindow }
        val left = area.minOf { it.left }.toInt()
        val width = area.dropLast(1).maxOf { it.right }.toInt() - left
        return IntArray(width * 2).also { picture.getPixels(it, 0, width, left, (area[0].bottom - 5 * density).toInt(), width, 2) }
    }

    internal fun Window.focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }

    internal fun Window.rightClick(at: Offset) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val id = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val place = MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = 1f; size = 1f }
            val buttons = if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_SECONDARY else 0
            val event = MotionEvent.obtain(now, now, action, 1, arrayOf(id), arrayOf(place), 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            activity.dispatchTouchEvent(event)
            event.recycle()
            settle(2)
        }
        settle(20)
    }
}

/** The bar at the top of Blend in a real window: nothing is cut off, covered or out of reach, by finger, mouse, keyboard or screen reader. */
class TopNavigationTest : TopNavigationRoom() {
    private val simple = listOf("Library", "Feed", "Browse", "Search")

    private fun Window.menuShown() = nodes().any { "Plan to read" in it.label() && generateSequence(it) { n -> n.parent }.any { n -> n.config.getOrNull(SemanticsActions.OnClick) != null } }

    @Test
    fun `the bar stands in the middle of the header, whole, and leaves the title and the buttons alone`() {
        for (room in listOf(Room.Tablet, Room.TabletLandscape, Room.Landscape, Room.Foldable)) for (look in listOf(Look.Light, Look.LargestText)) {
            home(room, look).apply {
                checkBar(room, simple)
                val cover = pictures().minOf { it.left } / density
                assertEquals("$room: the covers begin at the page's margin", room.notch + 16f, cover, 2f)
                for (tab in listOf("Feed", "Browse")) {
                    press(bar().first { it.name().first() == tab }.boundsInWindow.center); settle(25)
                    assertEquals(tab, selected())
                    checkBar(room, listOf("Library", "Feed", "Browse") + bar().last().name().first())
                }
            }
        }
    }

    @Test
    fun `mouse and keys reach the bar`() {
        home(Room.TabletLandscape).apply {
            rightClick(bar()[0].boundsInWindow.center)
            assertTrue("a right click on Library opens its categories", menuShown())
            assertEquals("and selects nothing", "Library", selected())
            check(tap("Plan to read"))
            settle(20)
            assertTrue("the picked category is open", nodes().any { "Plan to read" in it.label() && y(it) < 100 && x(it) < 260 })
        }
        home(Room.TabletLandscape).apply {
            fun inBar() = bar().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.name()?.first()
            key(KeyEvent.KEYCODE_SHIFT_LEFT)
            val seen = mutableListOf(inBar())
            repeat(30) { key(KeyEvent.KEYCODE_TAB, View.FOCUS_FORWARD); seen += inBar() }
            assertEquals("the keys walk along the bar", simple, seen.filterNotNull().distinct())
            while (inBar() != "Browse") key(KeyEvent.KEYCODE_TAB, View.FOCUS_FORWARD)
            key(KeyEvent.KEYCODE_ENTER); settle(20)
            assertEquals("Browse", selected())
        }
    }

    @Test
    fun `what hides the bar at the bottom leaves this one alone`() {
        home(Room.Tablet).apply {
            CoroutineScope(Dispatchers.Main).launch { HomeScreen.showBottomNav(false) }
            settle(10)
            checkBar(Room.Tablet, simple)
        }
    }

    @Test
    fun `search opens in the header and gives the bar back`() {
        for (room in listOf(Room.Tablet, Room.TabletLandscape, Room.Landscape, Room.Foldable)) home(room).apply {
            check(tap("Search"))
            settle(30)
            val field = nodes().single { it.config.getOrNull(SemanticsActions.SetText) != null }
            assertTrue("$room: the field is in the header, at ${y(field)}", y(field) < 90)
            assertTrue("$room: ${field.size.width / density} dp wide", field.size.width / density >= 240)
            (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(40)
            assertTrue("$room: closed", nodes().none { it.config.getOrNull(SemanticsActions.SetText) != null })
            checkBar(room, simple)
        }
    }

    @Test
    fun `scrolled down the bar is its chosen item, and a tap brings the others back`() {
        // The low screen: the sample's titles all fit on a tablet, and a page that does not move folds nothing.
        home(Room.Landscape).apply {
            val whole = bar().size
            scroll(); settle(40)
            val folded = nodes().firstOrNull { node -> node.label().any { it.startsWith("Library, ") } && y(node) < 90 }
            assertTrue("folded: ${bar().map { it.name() }}", folded != null && folded.size.width / density < 170)
            press(folded!!.boundsInWindow.center); settle(40)
            assertEquals(whole, bar().size)
        }
    }

    @Test
    fun `from right to left the bar is mirrored`() {
        home(Room.Tablet, qualifiers = "+ar-ldrtl").apply {
            val bar = bar()
            assertEquals("${bar.map { it.name() }}", 4, bar.size)
            assertEquals("the search is at the left end", Role.Button, bar.first().config[SemanticsProperties.Role])
        }
    }

    @Test
    fun `the classic tabs and long names fit too`() {
        ui.navigationStyle().set(NavigationStyle.Classic)
        for (room in listOf(Room.Tablet, Room.Landscape, Room.TabletLandscape)) {
            home(room).apply { checkBar(room, bar().map { it.name().first() }); assertEquals(6, bar().size) }
            for (language in listOf("de-rDE", "ru-rRU")) home(room, qualifiers = "+$language", fontScale = 2f).apply { barTexts("$room $language") }
        }
    }
}

/** The mark of the open tab moves with the bar's motion, or not at all. */
class TopNavigationMotionTest : TopNavigationRoom() {
    @Test
    fun `the mark slides to the next tab, and stands there at once when the system asks for no motion`() {
        for (still in listOf(false, true)) {
            Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (still) 0f else 1f)
            home(Room.Tablet).apply {
                // Feed: what comes up behind the glass has no colour of its own to change it.
                press(bar()[1].boundsInWindow.center)
                // The page changes in the first frames; a mark that slides is still under way after them.
                settle(4)
                val soon = markStrip()
                settle(30)
                assertEquals("without motion: $still", still, soon.contentEquals(markStrip()))
            }
        }
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
}

/** What the bar leads to stays where it was. */
class TopNavigationTurnTest : TopNavigationRoom() {
    @Test
    fun `turning keeps the tab, and picking titles takes the header for as long as it lasts`() {
        home(Room.Tablet).apply {
            check(tap("Browse"))
            for (room in listOf(Room.TabletLandscape, Room.Tablet, Room.Landscape, Room.Foldable)) {
                turn(Look.Light, room)
                checkBar(room, listOf("Library", "Feed", "Browse", "Search every source"))
                assertEquals("$room", "Browse", selected())
            }
        }
        home(Room.Tablet).apply {
            val cover = pictures().filter { it.top > 100 * density }.minBy { it.top + it.left }.center
            touch(MotionEvent.ACTION_DOWN, listOf(cover))
            Thread.sleep(600)
            settle(6)
            touch(MotionEvent.ACTION_UP, listOf(cover))
            settle(20)
            check(tap("Select"))
            assertTrue(nodes().any { "1 selected" in it.label() })
            assertTrue("the actions have the header: ${bar().map { it.name() }}", bar().isEmpty())
            (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(40)
            checkBar(Room.Tablet, listOf("Library", "Feed", "Browse", "Search"))
        }
    }
}

/** What the review of 23 December found in the navigation of large windows. */
class WideNavigationReviewTest : TopNavigationRoom() {

    @After
    fun layout() = ui.tabletUiMode().delete()

    @Test
    fun `picked titles stay picked, their actions in place of the bar, when it goes to the bottom`() {
        home(Room.Foldable).apply {
            val cover = pictures().filter { it.top > 100 * density }.minBy { it.top + it.left }.center
            touch(MotionEvent.ACTION_DOWN, listOf(cover))
            Thread.sleep(600)
            settle(6)
            touch(MotionEvent.ACTION_UP, listOf(cover))
            settle(20)
            check(tap("Select"))
            assertTrue("the actions have the header: ${bar().map { it.name() }}", bar().isEmpty())
            ui.tabletUiMode().set(TabletUiMode.NEVER)
            settle(40)
            fun tabs() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && it.size.height > 0 }.map { it.name().first() }
            assertTrue("still picked", nodes().any { "1 selected" in it.label() })
            assertEquals("the actions for them in place of the bar", emptyList<String>(), tabs())
        }
    }

    @Test
    fun `settings stay on their page when a window folds and unfolds`() {
        fun Window.at(word: String) = nodes().filter { word in it.label() && it.size.height > 0 }.maxOfOrNull { x(it) }
        fun Window.panes(two: Boolean, word: String) {
            val at = at(word)
            assertTrue("$word at $at", at != null && if (two) at > 300 else at in 0f..200f)
        }
        home(Room.TabletLandscape).apply {
            push(SettingsScreen(SettingsScreen.Destination.About)); settle(30)
            panes(true, "Open source licenses")
            check(tap("Trackers")); settle(30)
            panes(true, "MyAnimeList")
            turn(Look.Light, Room.Foldable); settle(30)
            panes(false, "MyAnimeList")
            assertEquals("About is gone", null, at("Open source licenses"))
            turn(Look.Light, Room.TabletLandscape); settle(30)
            panes(true, "MyAnimeList")

            // A page inside a page.
            check(tap("Backup & sync")); settle(30)
            check(tap("Create backup", opensScreen = true)); settle(80)
            panes(true, "App settings")
            turn(Look.Light, Room.Foldable); settle(30)
            panes(false, "App settings")
            (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(80)
            panes(false, "Create backup")
            assertEquals("closed", null, at("App settings"))
            turn(Look.Light, Room.TabletLandscape); settle(30)
            panes(true, "Create backup")
            assertEquals("still closed", null, at("App settings"))
        }
    }
}
