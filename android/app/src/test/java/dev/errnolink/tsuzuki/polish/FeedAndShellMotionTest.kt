package dev.errnolink.tsuzuki.polish

import android.provider.Settings
import android.content.Intent
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.designsystem.DesignGalleryActivity
import dev.errnolink.tsuzuki.ui.shell.FoldDistance
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** What moves in Feed and around it, frame by frame, in Blend. */
class FeedAndShellMotionTest : RenderScenes() {
    private val update get() = Injekt.get<LibraryUpdateStatus>()

    @Before
    fun blend() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        SyncActivity.idle()
        runBlocking { update.stop() }
    }

    /** The control with this name, whether the name is its own or that of the words in it. */
    private fun Window.find(name: String): Rect? = nodes().filter { node -> node.label().any { it.startsWith(name) } }
        .firstNotNullOfOrNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }?.boundsInWindow

    private fun Window.names() = nodes().filter { !it.boundsInWindow.isEmpty }.mapNotNull { it.label().firstOrNull() }.takeLast(30)

    private fun Window.need(name: String): Rect = find(name) ?: error("no $name among ${names()}")

    /** Top of the day below, which an open panel pushes down. */
    private fun Window.below(): Float = nodes().first { node -> node.label().any { it == "Yesterday" } }.boundsInWindow.top

    private fun Window.frames(count: Int, value: Window.() -> Float): List<Float> = List(count) { frame(); value() }

    private fun assertSmooth(what: String, values: List<Float>, most: Float) = values.zipWithNext().forEachIndexed { i, (a, b) ->
        assertTrue("$what jumps by ${b - a} px in frame $i: $values", abs(b - a) <= most)
    }

    @Test
    fun `chapters drop out of a cover, move to another and go back, also halfway`() {
        feedDays()
        val window = tab(HomeScreen.Tab.Updates)
        try {
            window.settleImages()
            val (a, b) = SampleTitles
            val shut = window.below()
            val step = 90 * window.density

            check(window.tap(a.title, settles = false))
            val opening = window.frames(36) { below() }
            assertSmooth("opening", opening, step)
            assertEquals("opens one way", opening.sorted(), opening)
            window.settle(10)
            val open = window.below()
            assertTrue("the panel has room", open - shut > 200 * window.density)
            assertTrue("two frames after 460 ms it is there: ${open - opening[30]}", open - opening[30] < 0.03f * (open - shut))
            assertTrue("and not at once: $opening", open - opening[17] > 0.1f * (open - shut))
            assertNotNull(window.find("Continue, ") ?: window.find("Read, "))

            check(window.tap(b.title, settles = false))
            val across = window.frames(26) { below() }
            window.settle(10)
            val other = window.below()
            assertTrue("it goes straight to the height of its neighbour: $across, $other", other > shut + 100 * window.density && across.min() >= other - 1f)

            window.tapCover(b.title, settles = false)
            val closing = window.frames(8) { below() }
            assertSmooth("closing", closing, step)
            val turned = closing.last()
            assertTrue("halfway: $turned", turned > shut + 5 && turned < other - 5)
            window.tapCover(b.title, settles = false)
            val again = window.frames(20) { below() }
            assertTrue("turns where it is: $turned, then $again", abs(again.first() - turned) < step / 2 && again.min() > shut + 1)
            window.settle(10)

            window.tapCover(b.title)
            assertEquals("shut again", shut, window.below(), 1f)
            assertNull(window.find("Open title page"))
        } finally {
            window.close()
        }
    }

    @Test
    fun `a pressed button widens and its neighbours give way`() {
        // Browse has one button there now, so the group is tried where the app's parts are shown.
        val window = Window.open(DesignGalleryActivity::class.java, Intent())
        try {
            window.settle(20)
            check(window.reveal("Actions — press one, it grows"))
            window.scrollPage(200f)
            // The page has another "Delete" further up.
            fun row() = listOf("Read", "Save", "Delete").map { name -> window.nodes().last { name in it.label() }.boundsInWindow }
            val rest = row()
            window.touch(MotionEvent.ACTION_DOWN, listOf(rest[1].center))
            window.await("wider button") { row()[1].width > rest[1].width * 1.1f }
            window.settle(10)
            val held = row()
            assertTrue("wider: ${rest[1]} to ${held[1]} among ${window.names()}", held[1].width > rest[1].width * 1.1f)
            assertTrue(held[0].width < rest[0].width)
            assertTrue(held[2].width < rest[2].width)
            assertEquals("the same row", rest[2].right - rest[0].left, held[2].right - held[0].left, 1f)
            assertEquals(rest.sumOf { it.width.toDouble() }, held.sumOf { it.width.toDouble() }, 1.0)
            window.touch(MotionEvent.ACTION_CANCEL, listOf(rest[1].center))
            window.await("button at rest") { abs(row()[1].width - rest[1].width) <= 1f }
        } finally {
            window.close()
        }
    }

    /** How far a finger goes until the bar begins to fold for good, in dp, and the frames it then takes. */
    private fun fold(tab: HomeScreen.Tab): Pair<Float, Int> {
        val window = tab(tab)
        try {
            window.settleImages()
            val page = window.activity.window.decorView
            val from = Offset(page.width / 2f, page.height * 0.72f)
            val step = 2 * window.density
            window.touch(MotionEvent.ACTION_DOWN, listOf(from))
            assertNull("$tab starts with the whole bar", window.find("Library, "))
            var gone = 0
            while (window.find("Library, ") == null && window.find("Feed, ") == null && window.find("Browse, ") == null) {
                gone++
                check(gone < 200) { "$tab never folds: ${window.names()}" }
                window.touch(MotionEvent.ACTION_MOVE, listOf(from.copy(y = from.y - gone * step)))
            }
            fun bar() = (window.find("Library, ") ?: window.find("Feed, ") ?: window.need("Browse, ")).width
            val widths = mutableListOf(bar())
            while (widths.size < 80 && (widths.size < 4 || widths.takeLast(4).let { it.max() - it.min() > 0.5f })) { window.frame(); widths += bar() }
            println("NOTE bar $tab $widths")
            val frames = widths.size - 3
            window.touch(MotionEvent.ACTION_CANCEL, listOf(from))
            return gone * 2f to frames
        } finally {
            window.close()
        }
    }

    @Test
    fun `without animations the bar folds after the same distance`() {
        fullFeed()
        val moving = fold(HomeScreen.Tab.Updates).first
        Settings.Global.putFloat(app.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        try {
            assertEquals(moving, fold(HomeScreen.Tab.Updates).first, 2f)
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
        }
    }

    @Test
    fun `the bar folds after the same distance on every tab`() {
        fullFeed()
        val today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT MIN(_id), $today + MIN(_id), 90000 FROM chapters GROUP BY manga_id", "history")
        val tabs = listOf(HomeScreen.Tab.Library(), HomeScreen.Tab.Updates, HomeScreen.Tab.Browse(), HomeScreen.Tab.History)
        val folds = tabs.associateWith(::fold)
        println("NOTE folds ${folds.values}")
        val distances = folds.values.map { it.first }
        assertTrue("$folds", distances.max() - distances.min() <= 2f)
        // The touch slop comes on top of the distance.
        assertTrue("$folds", distances.min() >= FoldDistance.value && distances.max() <= FoldDistance.value + 24f)
        assertTrue("$folds", folds.values.map { it.second }.let { it.max() - it.min() <= 4 })
    }

    // The gap above the page says what the chip and its card said before the pull panel (docs/PULL-PANEL.md, 24 December).

    /** Whether words that begin with [text] stand anywhere in the window. */
    private fun Window.says(text: String) = nodes().any { node -> node.label().any { it.startsWith(text) } }

    /** The first cover's top: the page's place. */
    private fun Window.page() = pictures().minOf { it.top }

    @Test
    fun `a quiet sync says nothing, one that was asked for has the gap, and a second ask opens it instead of a message`() {
        val window = tab(HomeScreen.Tab.Library())
        try {
            window.settleImages()
            val home = window.page()
            SyncActivity.start(userStarted = false)
            window.settle(60)
            assertFalse(window.says("Syncing library"))
            assertEquals("the page stays where it is", home, window.page(), 1f)
            // Its end is not said either: it brought nothing and nobody asked.
            SyncActivity.done(userStarted = false)
            window.settle(40)
            assertFalse("nor of its end", window.says("Library synced"))

            SyncActivity.start(userStarted = true)
            window.await("the gap") { says("Syncing library") }
            window.settle(20)
            assertTrue("the page gives way to one line: $home to ${window.page()}", window.page() >= home + 50 * window.density)

            update.refuse()
            window.settle(20)
            assertTrue("the ask opens what runs", window.says("Syncing library"))
            assertTrue("no message", window.nodes().none { node -> node.label().any { it == "An update is already running" } })

            SyncActivity.done(userStarted = true)
            window.await("result") { says("Library synced") }
            window.await("end of the result") { !says("Library synced") }
            window.settle(40)
            assertEquals("the page is back", home, window.page(), 1f)
        } finally {
            window.close()
        }
    }

    @Test
    fun `an update opens the gap above the page, Cancel takes it back, and what failed stays until it is swiped away`() {
        val window = tab(HomeScreen.Tab.Library())
        try {
            window.settleImages()
            val home = window.page()
            val led = LedUpdate().apply { begin(); count(12) }
            window.await("the gap") { says("Checking 12 of 48") }
            window.settle(20)
            val cancel = window.need("Cancel")
            assertTrue("the covers begin under the gap: ${window.page()} against the button's end ${cancel.bottom}", window.page() >= cancel.bottom)
            check(window.tap("Cancel"))
            window.settle(40)
            assertEquals("the page is back", home, window.page(), 1f)
            assertFalse("nothing is said of what was taken back", window.says("Checking 12 of 48"))
            LedUpdate.forget(app)
            window.settle(20)

            // An update that runs a while and ends with two titles that did not update.
            val again = LedUpdate().apply { begin(); miss(3); miss(5); count(48) }
            window.await("the gap again") { says("Checking 48 of 48") }
            again.finish(missed = 2)
            window.await("what failed") { says("2 titles didn't update") }
            assertNotNull(window.find("Retry"))
            window.settle(120)
            assertTrue("it stays", window.says("2 titles didn't update"))
            window.fling(Offset(206f, 640f) * window.density, Offset(206f, 500f) * window.density, steps = 9)
            window.settle(40)
            assertFalse("swiped away", window.says("2 titles didn't update"))
        } finally {
            window.close()
        }
    }
}

/** New chapters today and yesterday, more of the first title than a panel shows at once. */
/** Taps the cover itself: the name of an open title leads to its page. */
internal fun Window.tapCover(title: String, settles: Boolean = true) {
    val name = nodes().first { node -> node.label().any { it == title } }
    generateSequence(name) { it.parent }.first { it.config.getOrNull(SemanticsProperties.Selected) != null && it.config.getOrNull(SemanticsActions.OnClick) != null }
        .config[SemanticsActions.OnClick].action?.invoke()
    if (settles) settle(20)
}

internal fun feedDays() {
    val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    sql("UPDATE mangas SET date_added = 1", "mangas")
    sql(
        """UPDATE chapters SET date_fetch = CASE
        WHEN manga_id = 1 AND chapter_number >= 42 THEN $midnight + 3
        WHEN manga_id = 2 AND chapter_number >= 111 THEN $midnight + 2
        WHEN manga_id = 3 AND chapter_number = 27 THEN $midnight + 1
        WHEN manga_id IN (4,5) AND chapter_number = 60 THEN $midnight - 1
        ELSE 0 END""",
        "chapters",
    )
}
