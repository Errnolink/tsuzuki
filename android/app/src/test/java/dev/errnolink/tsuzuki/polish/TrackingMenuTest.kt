package dev.errnolink.tsuzuki.polish

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import dev.errnolink.tsuzuki.ui.details.dayRange
import dev.errnolink.tsuzuki.ui.details.scoreIndex
import dev.errnolink.tsuzuki.ui.details.toDay
import dev.errnolink.tsuzuki.ui.details.toMillis
import dev.errnolink.tsuzuki.ui.details.typedScore
import dev.errnolink.tsuzuki.ui.details.typesScores
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.LocalDate

/** The menu of the Tracking button on a title page. The trackers are made up. */
class TrackingMenuTest : RenderScenes() {
    private val one = MadeUpTracker(101, "Alpha List")
    private val two = MadeUpTracker(102, "Beta Shelf", scores = listOf("-", "bad", "fine", "good"), supportsReadingDates = false)

    @After
    fun close() = Window.closeAll()

    private fun stored(tracker: MadeUpTracker = one, id: Long = 2): Track = runBlocking { Injekt.get<GetTracks>().await(id).first { it.trackerId == tracker.id } }

    private fun tracking(vararg trackers: MadeUpTracker, before: () -> Unit = { trackers.forEach { link(it, 2, score = 2.0) } }): Window {
        useTrackers(*trackers)
        before()
        return titlePage().apply { menu("Tracking") }
    }

    @Test
    fun `one tracker opens at once and its values are changed in the menu`() {
        val window = tracking(one)
        assertEquals("97", window.state("Chapter"))
        repeat(3) { window.tap("Increase Chapter", settles = false); window.settle(2) }
        assertEquals("100", window.state("Chapter"))
        window.settle(40)
        assertEquals("three presses are one save", listOf(100), one.sent.map { it[1] })
        assertEquals(100.0, stored().lastChapterRead, 0.0)
        window.menu("Decrease Score")
        window.settle(30)
        assertEquals(1.0, stored().score, 0.0)
        window.menu("Status")
        window.menu("On hold")
        window.settle(30)
        assertEquals(3L, stored().status)
        assertEquals("nothing was lost on the way", 100.0, stored().lastChapterRead, 0.0)
        assertTrue(window.isOpen("Tracking"))
    }

    @Test
    fun `a chapter and a score can be typed and nonsense is not taken`() {
        val window = tracking(one)
        window.type("Chapter", "99")
        assertEquals(99.0, stored().lastChapterRead, 0.0)
        window.type("Chapter", "113")
        assertEquals("the title has 112 chapters", 99.0, stored().lastChapterRead, 0.0)
        assertEquals("99", window.state("Chapter"))
        window.type("Chapter", "")
        assertEquals(99.0, stored().lastChapterRead, 0.0)
        window.type("Score", "10")
        assertEquals(10.0, stored().score, 0.0)
        window.type("Score", "11")
        assertEquals(10.0, stored().score, 0.0)
        window.type("Chapter", "112")
        assertEquals("the last chapter completes the entry", 2L, stored().status)
    }

    @Test
    fun `a value that waits is saved when the menu closes`() {
        val window = tracking(one)
        window.tap("Increase Chapter", settles = false)
        window.settle(2)
        assertEquals(0, one.sent.size)
        (window.activity as ComponentActivity).onBackPressedDispatcher.onBackPressed()
        window.settle(8)
        assertEquals(98.0, stored().lastChapterRead, 0.0)
    }

    @Test
    fun `a save that fails says so and the old value comes back`() {
        one.broken = true
        val window = tracking(one)
        window.tap("Increase Chapter", settles = false)
        window.settle(2)
        assertEquals("98", window.state("Chapter"))
        window.settle(40)
        assertEquals("97", window.state("Chapter"))
        assertEquals(97.0, stored().lastChapterRead, 0.0)
        val words = "Alpha List did not save this. The old value stays."
        assertTrue(window.nodes().any { words in it.label() })
        one.broken = false
        window.menu("Increase Chapter")
        window.settle(40)
        assertEquals(98.0, stored().lastChapterRead, 0.0)
        assertFalse(window.nodes().any { words in it.label() })
    }

    @Test
    fun `two changes while the service is slow do not undo each other`() {
        val window = tracking(one)
        window.settle(10)
        val gate = CompletableDeferred<Unit>().also { one.slow = it }
        window.menu("Increase Chapter")
        window.settle(20)
        window.menu("Increase Score")
        window.settle(20)
        assertEquals("98", window.state("Chapter"))
        assertEquals("3", window.state("Score"))
        gate.complete(Unit)
        window.settle(40)
        assertEquals(98.0, stored().lastChapterRead, 0.0)
        assertEquals(3.0, stored().score, 0.0)
        assertEquals(listOf(98, 3), one.sent.last().subList(1, 3))
    }

    @Test
    fun `several trackers begin with their list and there is a way back`() {
        val window = tracking(one, two)
        assertEquals(listOf("Alpha List", "Beta Shelf", "Add tracker"), window.rows("Tracking"))
        window.menu("Beta Shelf")
        window.settle(20)
        assertEquals("fine", window.state("Score"))
        assertFalse("no dates where the service has none", window.nodes().any { "Started" in it.label() })
        window.menu("Increase Score")
        window.settle(40)
        assertEquals(3.0, stored(two).score, 0.0)
        assertEquals(2.0, stored(one).score, 0.0)
        window.back()
        assertTrue("the way back leads to the list first", window.isOpen("Tracking"))
        assertEquals(listOf("Alpha List", "Beta Shelf", "Add tracker"), window.rows("Tracking"))
        window.menu("Alpha List")
        window.settle(20)
        // The page under the menu has a Back of its own.
        window.controls().last { "Back" in it.label() }.config[SemanticsActions.OnClick].action!!.invoke()
        window.settle(20)
        assertTrue("Beta Shelf" in window.rows("Tracking"))
        window.back()
        assertFalse(window.isOpen("Tracking"))
    }

    @Test
    fun `a day is set and taken away`() {
        val window = tracking(one)
        window.nodes().first { "Started, Set date" in it.label() }.config[SemanticsActions.OnClick].action!!.invoke()
        window.settle(20)
        window.menu("Decrease Day")
        assertEquals("nothing is saved before Save", 0, one.sent.size)
        window.menu("Save")
        window.settle(30)
        assertEquals(LocalDate.now().minusDays(1), stored().startDate.toDay())
        window.controls().first { node -> node.label().any { it.startsWith("Started, ") } }.config[SemanticsActions.OnClick].action!!.invoke()
        window.settle(20)
        window.menu("Remove date")
        window.settle(30)
        assertEquals(0L, stored().startDate)
    }

    @Test
    fun `no linked tracker leads to the sheet that links one`() {
        val window = tracking(one, two) {}
        assertEquals(listOf("Add tracker"), window.rows("Tracking"))
        window.menu("Add tracker")
        window.settle(60)
        assertFalse("the menu is gone", "Add tracker" in window.rows("Tracking"))
        assertTrue(window.nodes().flatMap { it.label() }.takeLast(30).toString(), window.nodes().any { "Track on Alpha List" in it.label() })
    }

    // Scores and days, without a page

    private fun entry(score: Double = 0.0, start: Long = 0, finish: Long = 0) = Track(1, 2, 1, 1, null, "", 0.0, 0, 1, score, "", start, finish, false)

    /** The app's own trackers, asked only for their lists of scores. */
    @Test
    fun `every score of every tracker finds its place again`() {
        val manager = Injekt.get<TrackerManager>()
        val type = Injekt.get<TrackPreferences>().anilistScoreType()
        val formats = manager.trackers.filter { it !is Anilist }.map { null to it } +
            listOf("POINT_100", "POINT_10", "POINT_10_DECIMAL", "POINT_5", "POINT_3").map { it to manager.aniList }
        var seen = 0
        formats.forEach { (format, tracker) ->
            if (format != null) type.set(format)
            val scores = tracker.getScoreList()
            scores.indices.forEach { index ->
                val name = "${tracker.name} ${format.orEmpty()} ${scores[index]}"
                assertEquals(name, index, tracker.scoreIndex(entry(tracker.indexToScore(index))))
                if (tracker.typesScores() && index > 0) assertEquals("$name typed", index, tracker.typedScore(scores[index]))
                seen++
            }
            assertEquals("${tracker.name} ${format.orEmpty()}", format != "POINT_5" && format != "POINT_3" && scores.isNotEmpty(), tracker.typesScores())
        }
        assertTrue("$seen scores", seen > 380)
        type.set("POINT_10_DECIMAL")
        assertEquals("a comma is a point", 85, manager.aniList.typedScore("8,5"))
        assertNull(manager.aniList.typedScore("8.55"))
        assertNull("Kitsu has no half point", manager.kitsu.typedScore("0.5"))
    }

    @Test
    fun `a start is not after the end and nothing is after today`() {
        val today = LocalDate.of(2026, 12, 24)
        val spring = LocalDate.of(2026, 3, 1)
        assertEquals(today, entry().dayRange(true, today).endInclusive)
        assertEquals(spring, entry(finish = spring.toMillis()).dayRange(true, today).endInclusive)
        assertEquals(spring, entry(start = spring.toMillis()).dayRange(false, today).start)
        assertEquals(today, entry(start = spring.toMillis()).dayRange(false, today).endInclusive)
        assertEquals(spring, spring.toMillis().toDay())
    }
}
