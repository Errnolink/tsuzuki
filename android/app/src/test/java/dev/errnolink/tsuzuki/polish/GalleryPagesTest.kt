package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import exh.source.EXH_SOURCE_ID
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import exh.source.ExhPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The previews on a gallery's page: where a tap leads, and that only what is on screen is asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GalleryPagesTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication

    @After
    fun close() = Window.closeAll()

    private fun title(id: Long = GalleryTitle): Window {
        Window.configure(Look.Light)
        return Window.home().apply { settle(12); push(MangaScreen(id)); settle(20); settleImages() }
    }

    private fun Window.has(label: String) = nodes().any { label in it.label() }

    private fun Window.pages() = nodes().flatMap { it.label() }.mapNotNull { Regex("Page (\\d+)").matchEntire(it)?.groupValues?.get(1)?.toInt() }.distinct()

    private fun Window.awaitPages(site: SampleGallery) {
        runCatching { await("the previews", 20) { pages().isNotEmpty() && site.sheets.isNotEmpty() } }
            .onFailure { throw AssertionError("asked ${site.asked}, on screen ${nodes().flatMap { it.label() }}", it) }
        settleImages()
    }

    @Test
    fun `the row asks the site once, and a tap opens the reader at that page`() {
        val site = SampleGallery(app).also { it.install() }
        title().run {
            awaitPages(site)
            assertEquals("no search for related titles either: ${site.asked}", 2, site.asked.size)
            assertEquals(1, site.listings.size)
            assertEquals(1, site.sheets.size)
            val started = shadowOf(app)
            while (started.nextStartedActivity != null) Unit
            assertTrue(tap("Page 3"))
            val reader = generateSequence { started.nextStartedActivity }.first { it.component?.className == ReaderActivity::class.java.name }
            assertEquals(2, reader.getIntExtra("page", -1))
            assertEquals(GalleryTitle, reader.getLongExtra("manga", -1))
        }
    }

    @Test
    fun `all pages ask only for what is on screen`() {
        val site = SampleGallery(app).also { it.install() }
        title().run {
            awaitPages(site)
            assertTrue(tap("Pages", opensScreen = true))
            settle(20)
            awaitPages(site)
            assertTrue("${pages()}", pages().max() <= 20)
            assertEquals("65 pages need 4, the screen 1", 1, site.listings.size)
            assertEquals(1, site.sheets.size)
        }
    }

    @Test
    fun `a gallery the site does not show has no row and is asked once`() {
        val site = SampleGallery(app).also { it.failing = 404; it.install() }
        title().run {
            await("the failure", 20) { site.listings.isNotEmpty() && !has("Pages") }
            settle(60)
            assertTrue("${site.listings}", site.listings.count { "p=0" in it } <= 1)
        }
    }

    @Test
    fun `the facts ask for nothing, and the uploader is one search`() {
        val site = SampleGallery(app).also { it.install(); it.describe() }
        title().run {
            awaitPages(site)
            listOf("Manga", "English", "4.62", "65 pages", "148.0 MB", "1,204", "lanternworks").forEach { assertTrue(it, has(it)) }
            assertEquals("the previews only: ${site.asked}", 2, site.asked.size)
            assertTrue(tap("lanternworks", opensScreen = true))
            await("the search", 20) { site.asked.any { "f_search" in it } }
            settle(20)
            assertEquals("${site.asked}", 3, site.asked.size)
            assertTrue(site.asked.last(), "uploader" in site.asked.last() && "lanternworks" in site.asked.last())
        }
    }

    @Test
    fun `a gallery that was given away has no uploader to search for`() {
        val site = SampleGallery(app).also { it.install(); it.describe { uploader = "(Disowned)" } }
        title().run {
            awaitPages(site)
            assertTrue(has("(Disowned)"))
            tap("(Disowned)")
            settle(20)
            assertEquals(2, site.asked.size)
        }
    }

    @Test
    fun `a list shows the facts that came with it, and none with the switch off`() {
        val site = SampleGallery(app).also { it.install() }
        fun list() = Window.home().apply {
            settle(12); push(BrowseSourceScreen(EXH_SOURCE_ID, null)); settle(20)
            await("the list", 20) { has("Night Bus to Minase") }
            settleImages()
        }
        Window.configure(Look.Light)
        list().run {
            assertTrue(has("Doujinshi") && has("English") && has("56 pages") && has("S. Tolland"))
            assertEquals("the list itself: ${site.asked}", 1, site.asked.size)
            close()
        }
        Injekt.get<ExhPreferences>().enhancedEHentaiView().set(false)
        list().run { assertFalse(has("56 pages")) }
        assertEquals("the same without the rows", 2, site.asked.size)
    }

    @Test
    fun `nothing of it shows on other titles or while the feature is off`() {
        val site = SampleGallery(app).also { it.install(); it.describe() }
        title(2L).run { settle(30); assertFalse(has("Pages")); close() }
        Injekt.get<ExhPreferences>().isHentaiEnabled().set(false)
        Thread.sleep(300)
        title().run { settle(30); assertFalse(has("Pages")); assertFalse(has("lanternworks")) }
        assertEquals(0, site.asked.size)
    }
}
