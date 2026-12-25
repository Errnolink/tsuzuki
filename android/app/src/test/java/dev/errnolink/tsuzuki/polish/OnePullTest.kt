package dev.errnolink.tsuzuki.polish

import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.work.WorkManager
import dev.errnolink.tsuzuki.ui.browse.AddSourcesScreen
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.CompletableDeferred
import mihon.feature.upcoming.UpcomingScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.api.get

/** One store that no request reaches. */
internal fun deafStore() = sql(
    "INSERT OR IGNORE INTO extension_store(index_url, name, badge_label, signing_key, contact_website, contact_discord, is_legacy, extension_list_url) " +
        "VALUES ('https://sample.invalid/index.json', 'Sample store', 'S', 'sample', 'https://sample.invalid', NULL, 0, NULL)",
    "extension_store",
)

internal fun forgetStores() = sql("DELETE FROM extension_store", "extension_store")

/** Every page besides Library and Feed that a pull loads again, under a real finger in the real app. */
class OnePullTest : RenderScenes() {
    @Before
    fun blend() {
        Window.configure(Look.Light)
        mode(SourceMode.Ready)
        SampleSource.asked.set(0)
    }

    @After
    fun reset() {
        SampleSource.held?.complete(Unit)
        SampleSource.held = null
        mode(SourceMode.Ready)
        Window.closeAll()
        forgetStores()
        LedUpdate.forget(app)
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    private fun Window.says(text: String) = nodes().any { node -> node.label().any { it.startsWith(text) } }

    /** Where what carries [name] stands, in dp. */
    private fun Window.at(name: String) = nodes().filter { node -> node.label().any { it == name } }
        .maxOf { it.layoutInfo.coordinates.localToWindow(Offset.Zero).y / density }

    private fun Window.pull(by: Float = 180f) = Film(this, null).apply { down(206f, 420f); move(by, 24); up(); wait(50) }

    private fun browse() = tab(HomeScreen.Tab.Browse()).apply { settleImages() }
    private fun source() = screen(BrowseSourceScreen(app.sources[1].id, "eu.kanade.domain.source.interactor.POPULAR")).apply { settleImages() }
    private fun hold() = CompletableDeferred<Unit>().also { SampleSource.held = it }
    private val browsed get() = app.sources[1].name

    @Test
    fun `Browse slides down with the finger, loads its source once and closes without a word`() {
        val window = browse()
        val home = window.at("Sources")
        val before = SampleSource.asked.get()
        val held = hold()
        val finger = Film(window, null)
        finger.down(206f, 420f); finger.move(100f, 20)
        assertTrue(window.says("Pull down to refresh"))
        assertTrue("the page goes along", window.at("Sources") > home + 60)
        finger.move(80f, 20)
        assertTrue(window.says("Let go to refresh"))
        assertEquals("nothing loads under the finger", before, SampleSource.asked.get())
        finger.up(); finger.wait(60)
        assertTrue(window.says("Loading $browsed"))
        assertEquals("one line", 59f, window.at("Sources") - home, 1f)
        window.await("both lists") { SampleSource.asked.get() == before + 2 }

        // Swiped away it goes on unseen; the next pull shows it and asks nobody again.
        finger.down(206f, 520f); finger.move(-60f, 8); finger.up(); finger.wait(60)
        assertFalse(window.says("Loading"))
        window.scrollPage(-4000f)
        window.pull()
        assertTrue(window.says("Loading $browsed"))
        assertEquals(before + 2, SampleSource.asked.get())

        held.complete(Unit)
        window.await("the end") { !says("Loading") }
        window.settle(30)
        assertEquals(home, window.at("Sources"), 1f)
        assertEquals(before + 2, SampleSource.asked.get())
        assertFalse(window.says("Could not load"))
    }

    @Test
    fun `Browse that fails keeps its covers and says why, and one button tries again`() {
        val window = browse()
        val home = window.at("Sources")
        val covers = window.pictures().size
        mode(SourceMode.Failing)
        window.pull()
        window.await("the failure") { says("Could not load $browsed") }
        window.settle(30)
        assertTrue(window.says("$browsed isn't answering") || window.says("No Internet connection"))
        assertFalse("no words of the exception", window.says("The source did not answer"))
        assertTrue("$covers covers before, ${window.pictures().size} now", window.pictures().size >= covers - 2)
        val asked = SampleSource.asked.get()
        mode(SourceMode.Ready)
        assertTrue(window.tap("Retry"))
        window.await("the end") { !says("Loading") && !says("Could not load") }
        window.settle(30)
        assertEquals(asked + 2, SampleSource.asked.get())
        assertEquals(home, window.at("Sources"), 1f)

        mode(SourceMode.Failing)
        window.pull()
        window.await("the failure") { says("Could not load $browsed") }
        val finger = Film(window, null)
        finger.down(206f, 520f); finger.move(-60f, 8); finger.up(); finger.wait(60)
        assertFalse("swiped away", window.says("Could not load"))
    }

    @Test
    fun `cancel gives Browse back as it was, and the next pull loads again`() {
        val window = browse()
        val home = window.at("Sources")
        hold()
        window.pull()
        val asked = SampleSource.asked.get()
        assertTrue(window.tap("Cancel"))
        window.settle(30)
        assertFalse(window.says("Loading"))
        assertEquals(home, window.at("Sources"), 1f)
        SampleSource.held!!.complete(Unit)
        window.settle(20)
        val held = hold()
        window.pull()
        assertTrue(window.says("Loading $browsed"))
        window.await("the new load") { SampleSource.asked.get() == asked + 2 }
        window.settle(20)
        assertTrue("the end of the first does not close the second", window.says("Loading $browsed"))
        held.complete(Unit)
        window.await("the end") { !says("Loading") }
    }

    @Test
    fun `a finger catches Browse half way, sideways the rows of covers keep it`() {
        val window = browse()
        val home = window.at("Sources")
        val finger = Film(window, null)
        finger.down(206f, 420f); finger.move(110f, 20); finger.up(); finger.wait(6)
        assertTrue(window.at("Sources") > home + 8)
        finger.down(206f, 500f)
        val caught = window.at("Sources")
        finger.rest(25)
        assertEquals("it stands still", caught, window.at("Sources"), 0.5f)
        finger.up(); finger.wait(60)
        assertEquals(home, window.at("Sources"), 0.5f)

        // Sideways over the stack, and down as well.
        finger.down(300f, 300f); finger.move(50f, 14, dx = -200f)
        assertFalse(window.says("Pull down"))
        assertEquals(home, window.at("Sources"), 1f)
        finger.up(); finger.wait(60)

        // A row of covers below: the list has to stand at its top for a pull at all.
        window.scrollPage(400f)
        val row = window.nodes().first { it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null && it.boundsInWindow.top > 200 * window.density }.boundsInWindow.center / window.density
        finger.down(row.x, row.y); finger.move(40f, 14, dx = -180f)
        assertFalse(window.says("Pull down"))
        finger.up(); finger.wait(60)
        // The tab bar has its own swipes.
        window.scrollPage(-4000f)
        finger.down(120f, 850f); finger.move(-10f, 12, dx = 160f); finger.move(30f, 6)
        assertFalse(window.says("Pull down"))
    }

    @Test
    fun `a pull on Browse while it opens shows that load and asks nobody again`() {
        val held = hold()
        val window = tab(HomeScreen.Tab.Browse()).apply { settle(20) }
        window.await("the first load") { SampleSource.asked.get() == 2 }
        window.pull()
        assertTrue(window.says("Loading $browsed"))
        assertFalse("a source that is opened loads on", window.says("Cancel"))
        held.complete(Unit)
        window.await("the end") { !says("Loading") }
        assertEquals(2, SampleSource.asked.get())
    }

    @Test
    fun `an empty Browse can be pulled, and says nothing more when it stays empty`() {
        mode(SourceMode.Empty)
        val window = browse()
        val held = hold()
        window.pull()
        assertTrue(window.says("Loading $browsed"))
        held.complete(Unit)
        window.await("the end") { !says("Loading") }
        window.settle(20)
        assertFalse(window.says("Could not load"))
        mode(SourceMode.Failing)
        window.pull()
        window.await("the failure") { nodes().any { "Cancel" !in it.label() && it.label().any { said -> said.startsWith("Could not load") } } }
    }

    @Test
    fun `a source's page fails with a reason, tries again and closes`() {
        val window = source()
        val name = app.sources[1].name
        fun top() = window.pictures().minOf { it.top } / window.density
        val home = top()
        var asked = SampleSource.asked.get()
        val held = hold()
        window.pull()
        assertTrue(window.says("Loading $name"))
        assertFalse("nobody can stop it", window.says("Cancel"))
        assertEquals(59f, top() - home, 1f)
        window.pull(60f)
        window.await("one request") { SampleSource.asked.get() == asked + 1 }
        mode(SourceMode.Failing)
        held.complete(Unit)
        window.await("the failure") { says("Could not load $name") }
        window.settle(20)
        assertTrue("the covers stay", window.pictures().size > 3)
        assertEquals("said once, in the gap", 1, window.nodes().count { node -> node.label().any { it == "Retry" } })
        asked = SampleSource.asked.get()
        mode(SourceMode.Ready)
        assertTrue(window.tap("Retry"))
        window.await("the end") { !says("Loading") && !says("Could not load") }
        window.settle(30)
        assertEquals(asked + 1, SampleSource.asked.get())
        assertEquals(home, top(), 1f)

        // While titles are chosen the page scrolls and nothing else.
        assertTrue(window.tap("More")); assertTrue(window.tap("Select manga"))
        window.settle(20)
        assertTrue(window.tap("Select all"))
        window.settle(20)
        window.pull()
        assertFalse(window.says("Pull down") || window.says("Loading"))
        assertEquals(asked + 1, SampleSource.asked.get())
    }

    @Test
    fun `a source without results closes the gap and says it on the page`() {
        mode(SourceMode.Empty)
        val window = source()
        assertTrue(window.says("No results"))
        window.pull()
        window.await("the end") { !says("Loading") }
        window.settle(20)
        assertFalse(window.says("Could not load"))
        assertTrue(window.says("No results"))
    }

    private fun extensions(open: () -> Window) {
        val window = open().apply { offerExtensions(20); settle(20) }
        window.pull()
        assertTrue(window.says("Loading extensions"))
        window.await("the end") { !says("Loading extensions") }
        window.settle(20)
        // Without a store there is nothing to load, and that is no failure.
        assertFalse(window.says("Could not load"))

        deafStore()
        offerExtensions(20)
        window.settle(20)
        window.pull()
        assertTrue(window.tap("Cancel"))
        window.settle(40)
        assertFalse(window.says("Loading extensions") || window.says("Could not load"))
        window.pull()
        assertTrue(window.says("Loading extensions"))
        window.await("the failure") { says("Could not load the extensions") }
        window.settle(20)
        assertTrue("what was there stays", window.says(SampleTitles[0].title))
        assertTrue(window.tap("Retry"))
        assertTrue(window.says("Loading extensions"))
        window.await("the failure") { says("Could not load the extensions") }
        val finger = Film(window, null)
        finger.down(206f, 520f); finger.move(-60f, 8); finger.up(); finger.wait(60)
        assertFalse(window.says("Could not load"))
    }

    @Test
    fun `Add sources loads, is cancelled, fails and tries again`() = extensions { screen(AddSourcesScreen()) }

    @Test
    fun `Extensions loads, is cancelled, fails and tries again`() = extensions { screen(ExtensionsScreen()) }

    private fun works() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("LibraryUpdate-manual").get().filter { !it.state.isFinished }

    @Test
    fun `the release calendar shows the update panel of Library and Feed, and the Feed has it afterwards`() {
        expectReleases()
        val window = tab(HomeScreen.Tab.Updates).apply { settleImages(); push(UpcomingScreen()); settle(20) }
        val finger = Film(window, null)
        finger.down(206f, 420f); finger.move(180f, 24)
        assertTrue(window.says("Let go to update"))
        finger.up(); finger.wait(60)
        window.await("the work") { works().size == 1 }
        val led = LedUpdate().apply { begin(); count(12) }
        window.settle(10)
        assertTrue(window.says("Checking 12 of 48"))
        window.pull(60f)
        assertEquals("the same work", 1, works().size)
        led.find(3)
        window.settle(30)
        assertTrue("covers drop in here too", window.says("${SampleTitles[2].title}, 1 new"))
        led.count(48); led.finish()
        window.settle(20)
        assertTrue(window.says("1 new chapter"))
        window.navigator().pop()
        window.settle(40)
        assertTrue("one panel", window.says("1 new chapter"))
        finger.down(206f, 560f); finger.move(-120f, 8); finger.up(); finger.wait(60)
        assertFalse(window.says("1 new chapter"))
        led.apply { begin(); count(3); miss(5); count(48); finish(1) }
        window.settle(20)
        assertTrue(window.says("1 title didn't update"))
    }

    @Test
    fun `a screen reader finds the refresh on the name of the page`() {
        fun Window.act(label: String) = nodes().flatMap { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty() }.last { it.label == label }.action()
        val window = browse()
        val held = hold()
        assertTrue(window.act("Refresh"))
        window.settle(20)
        assertTrue(window.says("Loading $browsed"))
        held.complete(Unit)
        window.close()
        val page = source()
        hold()
        assertTrue(page.act("Refresh"))
        page.settle(20)
        assertTrue(page.says("Loading ${app.sources[1].name}"))
        page.close()
        val calendar = screen(UpcomingScreen())
        assertTrue(calendar.act("Update library"))
        calendar.settle(20)
        assertTrue(calendar.says("Checking for new chapters"))
    }

    @Test
    fun `with reduced motion Browse goes to its place without a swing`() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val window = browse()
        val home = window.at("Sources")
        hold()
        val finger = Film(window, null)
        finger.down(206f, 420f); finger.move(180f, 24); finger.up()
        val ways = List(40) { finger.wait(1); window.at("Sources") - home }
        assertTrue("$ways", ways.min() >= 58f)
    }

    @Test
    fun `Browse and the updates page pull the same way`() {
        val window = tab(HomeScreen.Tab.Browse()).apply { settleImages() }
        val held = hold()
        window.pull()
        assertTrue(window.says("Loading $browsed"))
        held.complete(Unit)
        window.await("the end") { !says("Loading") }
        window.close()
        val updates = screen(eu.kanade.tachiyomi.ui.updates.UpdatesTab)
        updates.pull()
        updates.await("the work") { works().size == 1 }
        assertTrue(updates.says("Checking for new chapters"))
    }
}
