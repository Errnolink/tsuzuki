package dev.errnolink.tsuzuki.polish

import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.sync.SyncActivity
import dev.errnolink.tsuzuki.ui.shell.SeenResults
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The gap above the page under a real finger, in the real app. */
class PullPanelTest : RenderScenes() {
    @Before
    fun blend() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Window.closeAll()
        LedUpdate.forget(app)
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    private fun library() = tab(HomeScreen.Tab.Library()).apply { settleImages() }

    private fun Window.says(text: String) = nodes().any { node -> node.label().any { it.startsWith(text) } }

    /** Where the first cover's name stands, in dp. */
    private fun Window.page() = nodes().filter { "Wavelength" in it.label() }
        .minOf { it.layoutInfo.coordinates.localToWindow(androidx.compose.ui.geometry.Offset.Zero).y / density }

    private fun Window.name() = nodes().first { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty().isNotEmpty() }.label().first()

    private fun works() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("LibraryUpdate-manual").get().filter { !it.state.isFinished }

    private fun Window.await(what: String, ready: () -> Boolean) = await(what, 8) { ready() }

    @Test
    fun `a pull starts one update and the next one only shows it`() {
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(206f, 330f)
        finger.move(100f, 20)
        assertTrue(window.says("Pull down to update"))
        finger.move(80f, 20)
        assertTrue(window.says("Let go to update"))
        assertEquals("nothing starts under the finger", 0, works().size)
        finger.up()
        finger.wait(60)
        window.await("the work") { works().size == 1 }
        assertEquals("one line", 59f, window.page() - home, 1f)

        val led = LedUpdate().apply { begin(); count(12) }
        window.settle(10)
        assertTrue(window.says("Checking 12 of 48"))
        // Swiped through: the page closes, the list goes on, and nothing about the update is left.
        window.fling(androidx.compose.ui.geometry.Offset(206f, 640f) * window.density, androidx.compose.ui.geometry.Offset(206f, 500f) * window.density, steps = 9)
        window.settle(40)
        assertTrue("the list has scrolled on", !window.says("Wavelength") || window.page() < home - 60f)
        assertFalse(window.says("Checking") || window.says("Updating"))

        window.nodes().first { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.boundsInWindow.height > 300 * window.density }
            .config[SemanticsActions.ScrollBy].action?.invoke(0f, -5000f)
        window.settle(40)
        assertEquals("back at the top is no pull", home, window.page(), 1f)
        led.count(20)
        finger.down(206f, 330f); finger.move(90f, 20); finger.up(); finger.wait(60)
        assertTrue(window.says("Checking 20 of 48"))
        assertEquals(59f, window.page() - home, 1f)
        assertEquals("the same work", 1, works().size)
    }

    @Test
    fun `an ask while one runs opens the gap and says nothing at the foot`() {
        val window = library()
        LedUpdate().apply { begin(userStarted = false); count(3) }
        window.settle(20)
        assertFalse("in the background it stays quiet", window.says("Checking"))
        Injekt.get<LibraryUpdateStatus>().refuse()
        window.settle(20)
        assertTrue(window.says("Checking 3 of 48"))
        assertFalse(window.says("An update is already running"))
        assertFalse(window.nodes().any { it.config.getOrNull(SemanticsProperties.LiveRegion) != null && it.label().isNotEmpty() })
    }

    @Test
    fun `sideways the finger belongs to the categories, downwards to the page, and neither to both`() {
        val window = library()
        val first = window.name()
        val home = window.page()
        val finger = Film(window, null)
        // Mostly sideways, and down as well.
        finger.down(330f, 330f); finger.move(90f, 14, dx = -260f)
        assertFalse(window.says("Pull down"))
        finger.up(); finger.wait(50)
        assertFalse("another category", window.name() == first)
        finger.down(80f, 330f); finger.move(40f, 14, dx = 260f); finger.up(); finger.wait(60)
        assertEquals(first, window.name())
        assertEquals(home, window.page(), 1f)

        // Mostly down, and sideways as well.
        finger.down(206f, 330f); finger.move(160f, 20, dx = 60f); finger.move(0f, 10, dx = 120f)
        assertTrue(window.says("Pull down") || window.says("Let go"))
        assertEquals(first, window.name())
        finger.move(-160f, 20)
        finger.up(); finger.wait(50)
        assertEquals(first, window.name())
        assertEquals(home, window.page(), 1f)
        assertEquals(0, works().size)
    }

    @Test
    fun `a swipe on the tab bar does not pull, and one gesture can pull and then scroll`() {
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(120f, 850f); finger.move(-10f, 12, dx = 160f); finger.move(30f, 6)
        assertFalse(window.says("Pull down"))
        finger.up(); finger.wait(60)
        window.close()

        val again = library()
        val hand = Film(again, null)
        hand.down(206f, 330f); hand.move(120f, 16)
        assertTrue(again.page() > home + 60)
        hand.move(-300f, 20)
        val scrolled = again.page()
        assertTrue("$scrolled of $home", scrolled < home - 120)
        assertFalse(again.says("Pull down"))
        // The same finger comes back down: first the list, then the page.
        hand.move(320f, 20)
        assertTrue(again.page() > home + 20)
        hand.up(); hand.wait(60)
        assertEquals(home, again.page(), 1f)
        assertEquals(0, works().size)
    }

    @Test
    fun `a finger catches the page in the middle of its way and presses nothing`() {
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(206f, 330f); finger.move(130f, 20); finger.up(); finger.wait(6)
        val way = window.page()
        assertTrue("$way", way > home + 8)
        finger.down(206f, 420f)
        val caught = window.page()
        finger.rest(25)
        assertEquals("it stands still", caught, window.page(), 0.5f)
        finger.up(); finger.wait(60)
        assertEquals("and goes home once let go", home, window.page(), 0.5f)
        assertTrue("no title opened", window.says("Wavelength"))
    }

    @Test
    fun `retry asks for the titles that failed and for no others`() {
        val window = library()
        LedUpdate().apply {
            begin()
            listOf(3L, 5L, 8L).forEach { miss(it) }
            count(48); finish(3)
        }
        window.settle(30)
        assertTrue(window.says("3 titles didn't update"))
        assertTrue(window.says("MangaDex isn't answering"))
        assertTrue(window.tap("Retry"))
        window.await("the work") { works().size == 1 }
        assertEquals(listOf(3L, 5L, 8L), workIds())
        assertFalse(window.says("3 titles didn't update"))
    }

    private fun workIds(): List<Long> {
        val id = works().single().id.toString()
        var ids = emptyList<Long>()
        kotlin.concurrent.thread {
            val database = Class.forName("androidx.work.impl.WorkManagerImpl").getMethod("getWorkDatabase").invoke(WorkManager.getInstance(app))
            val dao = database.javaClass.methods.first { it.name == "workSpecDao" }.apply { isAccessible = true }.invoke(database)
            val spec = dao.javaClass.methods.first { it.name == "getWorkSpec" }.apply { isAccessible = true }.invoke(dao, id)
            val input = spec.javaClass.getField("input").get(spec) as androidx.work.Data
            ids = input.getLongArray("manga_ids")!!.toList()
        }.join()
        return ids
    }

    @Test
    fun `cancel takes back the work that has not begun`() {
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(206f, 330f); finger.move(180f, 24); finger.up(); finger.wait(50)
        window.await("the work") { works().size == 1 }
        assertTrue(window.tap("Cancel"))
        window.await("its end") { works().isEmpty() }
        window.settle(20)
        assertEquals(home, window.page(), 1f)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("LibraryUpdate-manual").get().all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun `a cover in the gap opens its title, and the page is as always afterwards`() {
        val window = library()
        val home = window.page()
        LedUpdate().apply { begin(); find(3, 2); count(48); finish() }
        window.settle(40)
        assertTrue(window.tap("${SampleTitles[2].title}, 2 new chapters", settles = false))
        window.settle(30)
        window.navigator().pop()
        window.settle(40)
        assertFalse(window.says("2 new chapters"))
        assertEquals(home, window.page(), 1f)
    }

    /** The cover of [id] in the gap, null when the row does not show it. The page's own covers stand lower. */
    private fun Window.found(id: Long) = nodes().filter { node -> node.label().any { it.startsWith(SampleTitles[id.toInt() - 1].title + ", ") } }
        .map { it.boundsInWindow }.firstOrNull { it.width > 0f && it.bottom < page() * density }

    private fun Window.finds(led: LedUpdate, vararg ids: Long) = ids.forEach { led.find(it); settle(60) }

    @Test
    fun `the newest find stands first and the covers before it move along`() {
        val window = library()
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(40)
        window.finds(led, 3L)
        val first = window.found(3)!!.left
        window.finds(led, 5L, 8L)
        assertEquals("the newest at the start", first, window.found(8)!!.left, 1f)
        val slot = window.found(5)!!.left - first
        assertTrue("$slot", slot > 0f)
        assertEquals("then the one before it", first + 2 * slot, window.found(3)!!.left, 1f)

        led.find(2)
        val way = List(60) { window.frame(); window.found(8)!!.left }
        assertEquals("$way", way.sorted(), way)
        assertTrue("it moves along and does not jump: $way", way.zipWithNext().maxOf { (a, b) -> b - a } < slot / 2)
        assertEquals(first + slot, way.last(), 1f)
        assertEquals(first, window.found(2)!!.left, 1f)
    }

    @Test
    fun `a full row shows each new find, until it is scrolled by hand`() {
        val window = library()
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(40)
        window.finds(led, 3L)
        val first = window.found(3)!!
        for (id in listOf(5L, 8L, 2L, 11L, 7L, 9L, 6L)) {
            window.finds(led, id)
            assertEquals("find $id at the start", first.left, window.found(id)!!.left, 1f)
        }
        assertEquals("more than fit", null, window.found(3))

        val line = first.center.y
        val width = window.activity.window.decorView.width
        window.drag(Offset(width * 0.8f, line), Offset(width * 0.3f, line))
        window.settle(60)
        val seen = listOf(6L, 9L, 7L, 11L, 2L, 8L, 5L, 3L).associateWith { window.found(it)?.left }
        assertTrue("scrolled: $seen", (seen[6L] ?: -1f) < first.left - 1f)
        window.finds(led, 4L)
        assertEquals("it stays where the reader put it", seen, seen.mapValues { window.found(it.key)?.left })

        repeat(3) { window.drag(Offset(width * 0.2f, line), Offset(width * 0.9f, line)); window.settle(60) }
        assertEquals("the newest waits at the start", first.left, window.found(4)!!.left, 1f)
        window.finds(led, 10L)
        assertEquals("back at the start new ones come first again", first.left, window.found(10)!!.left, 1f)
    }

    /** How far the cover of [id] in the gap is above its place on each of the next frames, in dp. */
    private fun Window.falls(id: Long): List<Float> {
        val tops = List(75) {
            frame()
            nodes().filter { node -> node.label().any { it.startsWith(SampleTitles[id.toInt() - 1].title + ", ") } }
                .minOfOrNull { it.layoutInfo.coordinates.run { localToWindow(Offset(size.width / 2f, size.height / 2f)) }.y / density }
        }.filterNotNull()
        return tops.map { tops.last() - it }
    }

    @Test
    fun `the first cover drops in like the ones after it, and none that is there does it again`() {
        val window = library()
        val finger = Film(window, null)
        finger.down(206f, 330f); finger.move(180f, 24); finger.up(); finger.wait(50)
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(40)
        led.find(3)
        val first = window.falls(3)
        assertTrue("it comes from above: $first", first.max() > 45f)
        led.find(5)
        val second = window.falls(5)
        assertEquals("from the same height", second.max(), first.max(), 2f)

        // Swiped away and pulled out again: both are there already.
        window.fling(Offset(206f, 640f) * window.density, Offset(206f, 500f) * window.density, steps = 9)
        window.settle(40)
        window.scrollPage(-3000f)
        window.settle(40)
        finger.down(206f, 330f); finger.move(90f, 20); finger.up()
        val again = window.falls(3)
        assertTrue("$again", again.max() < 1f && again.min() > -1f)
    }

    @Test
    fun `at the end of a full row no piece of a cover is left`() {
        val window = library()
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(40)
        val ids = listOf(3L, 5L, 8L, 2L, 11L, 7L, 9L, 6L)
        window.finds(led, *ids.toLongArray())
        val line = window.found(6)!!.center.y
        val width = window.activity.window.decorView.width.toFloat()
        fun seen() = ids.mapNotNull { window.found(it) }.sortedBy { it.left }
        val whole = seen().first().width
        repeat(3) {
            window.drag(Offset(width * 0.8f, line), Offset(width * 0.3f, line))
            window.settle(60)
            val first = seen().first()
            assertTrue("a cover cut off at the beginning: ${seen()}", first.left >= window.density && first.width >= whole - 1f)
        }
        assertTrue("the oldest is in sight, whole: ${seen()}", window.found(3)!!.run { right <= width && this.width >= whole - 1f })
    }

    /** An update that has just ended and was read, as if by an app that has been closed since. */
    private fun before(vararg ids: Long) {
        LedUpdate().apply { begin(); ids.forEach { find(it) }; count(48); finish() }
        SeenResults.update = Injekt.get<LibraryUpdateStatus>().run.value
    }

    private fun Window.label() = nodes().filter { node -> node.label().any { it.startsWith("Found at ") } }.map { it.boundsInWindow }.single()

    @Test
    fun `right after an update the next one opens with its covers, and its own fall in before them`() {
        before(3, 5, 8, 2)
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(206f, 330f); finger.move(180f, 24); finger.up()
        val falls = window.falls(2)
        assertTrue("they are simply there: $falls", falls.max() < 1f && falls.min() > -1f)
        assertTrue(window.says("Checking for new chapters"))
        val rest = window.page() - home
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(40)
        assertEquals("nothing moves when the work begins", rest, window.page() - home, 1f)
        assertEquals("over the first of them", window.found(2)!!.left, window.label().left, 1f)
        assertTrue("clear of the covers", window.label().bottom <= window.found(2)!!.top)

        led.find(11)
        val fall = window.falls(11)
        assertTrue("$fall", fall.max() > 45f)
        assertTrue(window.found(11)!!.left < window.label().left)
        assertEquals("the label goes with its covers", window.found(2)!!.left, window.label().left, 1f)
        assertEquals("on one line", window.found(11)!!.top, window.found(2)!!.top, 1f)

        // In both: the old one goes, the others stay where they are.
        val third = window.found(5)!!.left
        led.find(8)
        var least = Float.MAX_VALUE
        var most = 0f
        repeat(60) { window.frame(); window.found(5)!!.left.let { least = minOf(least, it); most = maxOf(most, it) } }
        assertEquals(1, window.nodes().count { node -> node.label().any { it.startsWith(SampleTitles[7].title + ", 1 new") } && node.boundsInWindow.bottom < window.page() * window.density })
        assertTrue("$third, $least to $most", least > third - 2f && most < third + 2f)

        led.count(48); led.finish()
        window.settle(40)
        assertTrue("only its own count", window.says("2 new chapters"))
        window.settle(150)
        assertEquals("it stays", rest, window.page() - home, 1f)
    }

    @Test
    fun `with old covers and nothing new it says so and closes by itself`() {
        before(3)
        val window = library()
        val home = window.page()
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(60)
        assertTrue(window.page() > home + 100f)
        window.label()
        led.count(48); led.finish()
        window.settle(10)
        assertTrue(window.says("Nothing new"))
        window.await("its end") { window.page() < home + 1f }
    }

    @Test
    fun `the row of old covers scrolls by whole ones to its end`() {
        val ids = listOf(3L, 5L, 8L, 2L, 11L, 7L, 9L, 6L)
        before(*ids.toLongArray())
        val window = library()
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(60)
        window.finds(led, 17L)
        val line = window.found(17)!!.center.y
        val whole = window.found(17)!!.width
        val width = window.activity.window.decorView.width.toFloat()
        fun seen() = (ids + 17L + 18L).mapNotNull { window.found(it) }.sortedBy { it.left }
        window.drag(Offset(width * 0.8f, line), Offset(width * 0.45f, line))
        window.settle(60)
        val still = seen()
        assertTrue("scrolled: $still", window.found(17) == null)
        led.find(18)
        window.settle(60)
        assertEquals("the row stays where the reader has put it", still, seen())
        repeat(4) {
            window.drag(Offset(width * 0.8f, line), Offset(width * 0.4f, line))
            window.settle(60)
            val first = seen().first()
            assertTrue("a cover cut off at the beginning: ${seen()}", first.left >= window.density && first.width >= whole - 1f)
        }
        assertTrue("the oldest is in sight, whole: ${seen()}", window.found(3)!!.run { right <= width && this.width >= whole - 1f })
    }

    @Test
    fun `the reason for the failures of a run that also found chapters stands with their number`() {
        val window = library()
        LedUpdate().apply { begin(); find(3); listOf(5L, 8L).forEach { miss(it, reason = MissReason.NoChapters) }; count(48); finish(2) }
        window.settle(40)
        assertTrue(window.says("1 new chapter"))
        val said = window.nodes().filter { it.boundsInWindow.bottom < window.page() * window.density }.flatMap { it.label() }
        assertTrue("$said", "2 titles didn't update: No chapters found" in said)
        assertFalse("$said", said.any { line -> line.lines().any { it == "No chapters found" } })
    }

    @Test
    fun `right to left the newest find stands at the right`() {
        try {
            RuntimeEnvironment.setQualifiers("+ar-ldrtl")
            val window = library()
            val led = LedUpdate().apply { begin(); count(4) }
            window.settle(40)
            window.finds(led, 3L)
            val first = window.found(3)!!
            assertTrue("$first", first.center.x > window.activity.window.decorView.width / 2)
            window.finds(led, 5L, 8L)
            assertEquals(first.right, window.found(8)!!.right, 1f)
            assertTrue(window.found(5)!!.left > window.found(3)!!.left)
        } finally {
            RuntimeEnvironment.setQualifiers("+en-rUS-ldltr")
        }
    }

    @Test
    fun `sync and update make one line, and a failed sync keeps its secrets`() {
        val window = library()
        SyncActivity.start(userStarted = true)
        window.settle(10)
        assertTrue(window.says("Syncing library"))
        val led = LedUpdate().apply { begin(); count(4) }
        window.settle(10)
        assertTrue(window.says("Checking 4 of 48"))
        assertFalse(window.says("Syncing"))
        SyncActivity.failed(java.io.IOException("Failed to connect to /192.168.1.20:8080"), true)
        led.count(48); led.finish()
        window.settle(10)
        assertTrue(window.says("Nothing new"))
        window.await("the sync") { window.says("Sync failed") }
        assertTrue(window.nodes().flatMap { it.label() }.none { "192.168" in it })
    }

    @Test
    fun `a screen reader finds the update on the page's name`() {
        val window = library()
        val action = window.nodes().flatMap { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty() }.first { it.label == "Update library" }
        assertTrue(action.action())
        window.settle(20)
        assertTrue(window.says("Checking for new chapters"))
        window.await("the work") { works().size == 1 }
    }

    @Test
    fun `with reduced motion nothing turns or swings and covers only fade`() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val window = library()
        val home = window.page()
        val finger = Film(window, null)
        finger.down(206f, 330f); finger.move(180f, 24); finger.up()
        val ways = List(40) { finger.wait(1); window.page() - home }
        assertTrue("$ways", ways.min() >= 58f)
        val led = LedUpdate().apply { begin(); count(4) }
        finger.wait(30)
        led.find(3)
        finger.wait(3)
        fun cover() = window.nodes().first { node -> node.label().any { it.startsWith(SampleTitles[2].title + ", 1 new") } }.layoutInfo.coordinates
        val corners = List(20) {
            finger.wait(1)
            cover().let { it.localToWindow(androidx.compose.ui.geometry.Offset.Zero) to it.localToWindow(androidx.compose.ui.geometry.Offset(it.size.width.toFloat(), 0f)) }
        }
        assertEquals("it stays where it is and straight: $corners", 1, corners.distinct().size)
    }

    /** [count] titles more in the first category. */
    private fun titles(count: Int) {
        sql(
            """WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $count)
            INSERT INTO mangas(_id, source, url, title, status, thumbnail_url, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added)
            SELECT 10000 + i, m.source, '/many/' || i, 'Many ' || i, 1, m.thumbnail_url, 1, 1, 0, 0, 0, 1 FROM n JOIN mangas m ON m._id = 1 + i % 20""",
            "mangas",
        )
        sql("INSERT INTO mangas_categories(manga_id, category_id) SELECT _id, (SELECT category_id FROM mangas_categories WHERE manga_id = 1) FROM mangas WHERE _id > 10000", "mangas_categories")
    }

    /** Something waits to be measured or placed again. */
    private fun Window.unmeasured(): Boolean {
        fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
        return activity.window.decorView.all().filterIsInstance<ViewRootForTest>().any { it.hasPendingMeasureOrLayout }
    }

    @Test
    fun `with 1000 titles a moving page composes and measures nothing`() {
        titles(1000)
        try {
            val window = library()
            val finger = Film(window, null)
            finger.down(206f, 330f)
            finger.move(60f, 12)
            fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
            var composed = changes()
            val composedPerFrame = mutableListOf<Long>()
            val measured = mutableListOf<Boolean>()
            finger.beforeDraw = {
                composedPerFrame += changes() - composed
                composed = changes()
                measured += window.unmeasured()
            }
            val from = window.page()
            // Under the finger, on this side of the turning point, and then on its spring until just before it is home.
            repeat(30) { finger.move(if (it < 15) 2f else -2f, 1) }
            val moved = window.page()
            finger.up()
            finger.wait(5)
            assertTrue("$from, $moved, ${window.page()}", window.page() < moved - 10)
            println("NOTE 1000 titles, ${measured.size} frames: composed $composedPerFrame measured $measured")
            assertEquals("frames that composed", 0, composedPerFrame.count { it > 0 })
            assertEquals("frames that measured", 0, measured.count { it })

            // Both counters do count: a cover that opens the gap is composed and measured.
            finger.wait(60)
            measured.clear()
            composedPerFrame.clear()
            LedUpdate().apply { begin(); find(3) }
            finger.wait(6)
            assertTrue("$composedPerFrame $measured", composedPerFrame.any { it > 0 } && measured.any { it })
            repeat(3) { window.scrollPage(3000f) }
            assertTrue("the many are in the list", window.says("Many "))
        } finally {
            sql("DELETE FROM mangas WHERE _id > 10000", "mangas", "mangas_categories")
        }
    }
}
