package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** A gallery's page with the row of its pages, and all of them. */
class RenderGalleryPagesTest : RenderScenes() {
    private val all = LightDark + Look.LargestText

    private fun title(failing: Int? = null): Window {
        SampleGallery(app).also { it.failing = failing; it.install(); it.describe() }
        return screen(MangaScreen(GalleryTitle)).apply { settleImages() }
    }

    private fun Window.pages() = apply {
        check(reveal("Pages")) { "No row of pages" }
        check(tap("Pages", opensScreen = true)) { "The row does not open" }
        settleImages()
        Thread.sleep(400)
        settle(20)
    }

    private val rows get() = Injekt.get<ExhPreferences>().enhancedEHentaiView()

    private fun browse(): Window {
        SampleGallery(app).install()
        return screen(BrowseSourceScreen(EXH_SOURCE_ID, null)).apply {
            await("the list", 20) { nodes().any { node -> "Orbit Kitchen" in node.label() || "Cat Shift at the Bathhouse" in node.label() } }
            settleImages()
        }
    }

    @Test
    fun render() = render(
        listOf(
            Scene("gallery-title", all) { title() },
            Scene("gallery-row", all) { title().apply { check(reveal("Pages")); settle(20); scrollPage(220f); settleImages() } },
            Scene("gallery-facts", all) { title().apply { scrollPage(130f); settleImages() } },
            Scene("gallery-pages", all) { title().pages() },
            Scene("gallery-failed", LightDark) { title(failing = 503) },
            Scene("gallery-browse", all) { browse() },
            Scene("gallery-browse-down", LightDark) { browse().apply { scroll(); settleImages() } },
            Scene("gallery-browse-plain", LightDark, undo = { rows.delete() }) { rows.set(false); browse() },
        ),
    )
}
