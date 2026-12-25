package dev.errnolink.tsuzuki.polish

import android.provider.Settings
import android.view.MotionEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import kotlin.math.roundToInt

/** What a finger, a screen reader, large text and a wide page do with Continue. */
class ContinueFoldGestureTest : RenderScenes() {
    private val window by lazy { screen(MangaScreen(2)).also { it.settleImages() } }

    @Before
    fun blend() = blend(Look.Light)

    private fun blend(look: Look, room: Room = Room.Phone) {
        Window.configure(look, room)
        ContinueFoldMemory.set(false)
    }

    @After
    fun reset() {
        window.close()
        ContinueFoldMemory.set(false)
        Window.configure(Look.Light)
    }

    private fun continueButton() = window.nodes().first { node ->
        node.label().any { it.startsWith("Continue") } && node.config.getOrNull(SemanticsActions.OnClick) != null
    }

    private fun bounds() = continueButton().boundsInWindow

    /** The buttons of the row from start to end, as far as a reader and a finger find them. */
    private fun row(): List<Rect> = (listOf(bounds()) + actions().map(::action)).sortedBy { it.left }

    private fun action(name: String): Rect = window.nodes().first { node ->
        name in node.label() && node.boundsInWindow.let { it.width > 0f && it.top >= bounds().top - 1f && it.bottom <= bounds().bottom + 80 * window.density } && node.config.getOrNull(SemanticsActions.OnClick) != null
    }.boundsInWindow

    private fun isFolded() = "Notes" in actions() && bounds().width < 110 * window.density

    /** The way the button narrows: from open to a fifth of the row. */
    private fun travel(): Float {
        val row = row()
        val cut = 3 * window.density
        return bounds().width - (row.last().right - row.first().left - 4 * cut) / 5
    }

    /** Every button but an open Continue has one width, all cuts are one width, and the row is full. */
    private fun assertEven(folded: Boolean) {
        val row = row()
        assertEquals("folded=$folded: $row", if (folded) 5 else 4, row.size)
        val equal = if (folded) row else row.filter { it != bounds() }
        equal.forEach { assertEquals("one width, folded=$folded: $row", equal.first().width, it.width, 0.01f) }
        row.zipWithNext { a, b -> assertEquals("one cut, folded=$folded: $row", (3 * window.density).roundToInt().toFloat(), b.left - a.right, 0.01f) }
        row.forEach { assertTrue("room for a finger: $it", it.width >= 47.9f * window.density && it.height >= 47.9f * window.density) }
    }

    /** Moves the finger by [part] of the way, holds it still and lifts it. */
    private fun pull(part: Float) {
        val from = bounds().center
        val to = from.copy(x = from.x - part * travelled)
        window.drag(from, to, lift = false, steps = 12)
        window.hold(to)
        window.lift(to)
        window.settle(40)
    }

    private var travelled = 0f

    private fun actions(): List<String> {
        val line = bounds()
        return listOf("Library", "Tracking", "Merge", "Covers", "Notes").filter { name ->
            window.nodes().any { node ->
                name in node.label() && node.boundsInWindow.let { it.width >= 30 * window.density && it.top >= line.top - 20f && it.bottom <= line.bottom + 80 * window.density } &&
                    generateSequence(node) { it.parent }.none { it.config.isClearingSemantics }
            }
        }
    }

    @Test
    fun `lifted before the middle it comes back, after the middle it folds`() {
        travelled = travel()
        pull(0.35f)
        assertFalse("a third of the way comes back", isFolded())
        assertFalse(ContinueFoldMemory.folded)
        pull(0.75f)
        assertTrue("three quarters fold it", isFolded())
        assertTrue(ContinueFoldMemory.folded)
        pull(-0.35f)
        assertTrue("and the same way back", isFolded())
        pull(-0.75f)
        assertFalse(isFolded())
    }

    @Test
    fun `open and folded, the buttons are equally wide and equally far apart`() {
        assertEven(folded = false)
        val ends = row().let { it.first().left to it.last().right }
        ContinueFoldMemory.set(true); window.settle(40)
        assertEven(folded = true)
        assertEquals(ends.first, row().first().left, 0.01f)
        assertEquals("the row keeps its end", ends.second, row().last().right, 4f)
    }

    @Test
    fun `right to left it is the same row, folded the other way`() {
        RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        try {
            val open = window.nodes().filter { it.config.getOrNull(SemanticsActions.OnLongClick)?.label == "Make Continue smaller" }.map { it.boundsInWindow }.first { !it.isEmpty }
            assertTrue("it starts at the right: $open", open.right > window.activity.window.decorView.width - 40 * window.density)
            window.drag(open.center, open.center.copy(x = open.right + open.width / 2)); window.settle(40)
            assertTrue("towards the start folds it", ContinueFoldMemory.folded)
        } finally {
            RuntimeEnvironment.setQualifiers("+en-ldltr")
        }
    }

    @Test
    fun `it follows the finger, also from another button, and a finger that turns takes it back`() {
        fun menus() = window.nodes().count { "Done" in it.label() }
        travelled = travel()
        val before = menus()
        val wide = bounds().width
        val from = action("Tracking").center
        val near = from.copy(x = from.x - travelled * 0.8f)
        window.drag(from, near, lift = false, steps = 16)
        val there = bounds().width
        assertTrue("most of the way: $wide, $there", there < wide - travelled * 0.5f)
        val back = near.copy(x = near.x + 30 * window.density)
        window.hold(near)
        repeat(6) { window.touch(MotionEvent.ACTION_MOVE, listOf(near.copy(x = near.x + (back.x - near.x) * (it + 1) / 6))) }
        assertEquals("as far back as the finger", there + 30 * window.density, bounds().width, 3f)
        window.lift(back)
        window.settle(40)
        assertEquals("nothing was tapped", before, menus())
    }

    @Test
    fun `a finger catches it while it moves`() {
        val open = bounds()
        window.fling(open.center, open.center.copy(x = open.center.x - travel() * 0.3f), steps = 3)
        window.frame()
        val moving = bounds()
        assertTrue("control: on its way: $moving", moving.width < open.width - 4f && moving.width > row().last().width + 4f)
        window.touch(MotionEvent.ACTION_DOWN, listOf(moving.center))
        val caught = bounds().width
        window.hold(moving.center)
        assertEquals("it stands under the finger", caught, bounds().width, 1f)
        assertTrue("control: caught before the end: $caught", caught > row().last().width + 4f)
        val back = moving.center.copy(x = moving.center.x + open.width)
        repeat(8) { window.touch(MotionEvent.ACTION_MOVE, listOf(moving.center.copy(x = moving.center.x + open.width * (it + 1) / 8))) }
        window.hold(back)
        window.lift(back)
        window.settle(40)
        assertEquals("and can take it back", open.width, bounds().width, 1f)
    }

    @Test
    fun `without motion it is folded at once`() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val open = bounds()
            continueButton().config[SemanticsActions.OnLongClick].action!!.invoke()
            repeat(3) { window.frame() }
            assertEven(folded = true)
            travelled = open.width - bounds().width
            pull(-0.75f)
            assertEquals("the finger still moves it", open.width, bounds().width, 1f)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test
    fun `a short fling is enough, both ways`() {
        val open = bounds()
        window.fling(open.center, open.center.copy(x = open.center.x - travel() * 0.4f))
        window.settle(40)
        assertTrue("thrown to the left", isFolded())
        val round = bounds()
        window.fling(round.center, round.center.copy(x = round.center.x + (open.width - round.width) * 0.4f))
        window.settle(40)
        assertFalse("thrown back", isFolded())
    }

    @Test
    fun `a scroll that starts on the button scrolls the page and nothing else`() {
        val started = shadowOf(RuntimeEnvironment.getApplication())
        while (started.nextStartedActivity != null) Unit
        val before = bounds()
        // A little sideways, as a thumb does it.
        window.drag(before.center, before.center.copy(x = before.center.x - 12 * window.density, y = before.center.y - 220 * window.density))
        window.settle(40)
        val moved = window.nodes().filter { node -> node.label().any { it.startsWith("Continue") } }.map { it.boundsInWindow }.filter { !it.isEmpty }
        assertTrue("the page moved: $before, $moved", moved.none { it.top > before.top - 60 * window.density })
        assertFalse("not folded", ContinueFoldMemory.folded)
        assertNull("no reader", started.nextStartedActivity)
    }

    @Test
    fun `a screen reader folds and unfolds without a swipe`() {
        assertEquals("Make Continue smaller", continueButton().config.getOrNull(SemanticsActions.OnLongClick)?.label)
        continueButton().config[SemanticsActions.OnLongClick].action!!.invoke(); window.settle(40)
        assertTrue(isFolded())
        assertEquals("the small button still says it all", listOf("Continue, Chapter 98, page 10"), continueButton().config.getOrNull(SemanticsProperties.ContentDescription))
        val wider = continueButton().config.getOrNull(SemanticsActions.CustomActions).orEmpty().single { it.label == "Make Continue wider" }
        wider.action(); window.settle(40)
        assertFalse(isFolded())
        assertTrue("no such action while it is wide", continueButton().config.getOrNull(SemanticsActions.CustomActions).orEmpty().isEmpty())
    }

    @Test
    fun `large text keeps the row, its one word and its fold`() {
        blend(Look.LargestText)
        assertEven(folded = false)
        ContinueFoldMemory.set(true); window.settle(40)
        assertEven(folded = true)
    }

    @Test
    fun `on a tablet the row is divided the same way`() {
        blend(Look.Light, Room.Tablet)
        assertEven(folded = false)
        val open = bounds()
        window.drag(open.center, open.center.copy(x = open.left - open.width)); window.settle(40)
        assertTrue(isFolded())
        assertEven(folded = true)
    }

    @Test
    fun `what found no place waits in the menu, folded or not`() {
        for (folded in listOf(false, true)) {
            ContinueFoldMemory.set(folded); window.settle(40)
            val beside = actions()
            assertTrue(window.tap("More title actions")); window.settle(30)
            val menu = window.nodes().filter { node -> generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsActions.OnClick) != null } && node.boundsInWindow.width > 0 }.flatMap { it.label() }
            assertTrue("Notes, folded=$folded: $beside, $menu", "Notes" in beside || "Notes" in menu)
            (window.activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); window.settle(30)
        }
    }
}
