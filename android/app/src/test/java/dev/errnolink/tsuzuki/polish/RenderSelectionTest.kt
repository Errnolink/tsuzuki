package dev.errnolink.tsuzuki.polish

import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.NavigationStyle
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private val All = listOf(Look.Light, Look.Dark, Look.LargestText, Look.HugeText)

private fun Window.start(title: String, vararg others: String) {
    withPopups = true
    settleImages()
    check(hold(title)) { nodes().flatMap { it.label() }.distinct() }
    tap("Select")
    others.forEach { check(tap(it)) { it } }
    settle(30)
}

/** The first chapter in sight below the header and the one after the next. */
private fun Window.chapters() {
    settleImages()
    if (nodes().none { node -> node.label().any { it.startsWith("Ch. 2") } }) { scroll(); settle(20) }
    val names = nodes().filter { it.boundsInWindow.top > 110 * density && it.boundsInWindow.bottom < activity.window.decorView.height - 90 * density }
        .flatMap { it.label() }.filter { it.startsWith("Ch. 2") }.distinct()
    start(names.first(), names.getOrNull(2) ?: names[1])
}

/** Choosing several items, on the pages of the library. */
class RenderSelectionTest : RenderScenes() {
    private fun classic(on: Boolean = true) = Injekt.get<UiPreferences>().navigationStyle().let { if (on) it.set(NavigationStyle.Classic) else it.delete() }

    // Only the first row is there on a phone on its side with very large text.
    private fun library() = Window.home().apply {
        settleImages()
        if (nodes().any { "Night Bus to Minase" in it.label() }) start("Paper Lanterns for Winter", "Night Bus to Minase") else start("Wavelength", "The Dragon's Librarian")
    }

    @Test
    fun render() = render(
        listOf(
            Scene("select-library", All) { library() },
            Scene("select-library-menu", All) { library().apply { check(tap("More actions")); settle(30) } },
            Scene("select-library-download", Light) { library().apply { check(tap("Download")); settle(30) } },
            Scene("select-library-rtl", LightDark) { RuntimeEnvironment.setQualifiers("+ar-ldrtl"); rightToLeft() },
            Scene("select-chapters", All) { screen(MangaScreen(3)).apply { chapters() } },
            Scene("select-updates", All, undo = { classic(false) }) {
                classic()
                sql("UPDATE mangas SET date_added = 1", "mangas")
                tab(HomeScreen.Tab.Updates).apply { start("Paper Lanterns for Winter") }
            },
        ),
    )

    private fun rightToLeft() = Window.home().apply {
        withPopups = true
        settleImages()
        check(hold("Paper Lanterns for Winter"))
        val word = activity.getString(tachiyomi.i18n.MR.strings.tsuzuki_select.resourceId)
        check(tap(word) || tap("Select")) { nodes().flatMap { it.label() }.distinct() }
        settle(30)
    }
}

/** The same on the pages that add to the library. */
class RenderSelectionBrowseTest : RenderScenes() {
    private fun Window.choose(vararg way: String) = apply {
        withPopups = true
        settleImages()
        way.forEach { check(tap(it)) { "$it: ${nodes().flatMap { it.label() }.distinct()}" } }
        // Titles of the Library behind the page have the same names and take no tap.
        check(SampleTitles.reversed().asSequence().filter { tap(it.title) }.take(2).count() == 2)
        settle(30)
    }

    @Test
    fun render() = render(
        listOf(
            Scene("select-source", All) { screen(BrowseSourceScreen(app.sources[1].id, null)).choose("More", "Select manga") },
            Scene("select-search", All) { screen(GlobalSearchScreen("river")).choose("Select results") },
            Scene("select-source-feed", LightDark) { screen(SourceFeedScreen(app.sources[1].id)).choose("More", "Select manga") },
        ),
    )
}
