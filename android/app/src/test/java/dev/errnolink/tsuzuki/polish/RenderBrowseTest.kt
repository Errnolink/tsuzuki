package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.browse.CoverSourceTag
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.Test

/** A finger takes the front cover to the left, by this part of its width. */
private fun Window.swipe(part: Float, lift: Boolean = true) {
    val from = Offset(activity.window.decorView.width * 0.6f, activity.window.decorView.height * 0.3f)
    drag(from, from.copy(x = from.x - part * 0.5f * activity.window.decorView.width), lift = lift, steps = 6)
    if (lift) settle(20)
}

class RenderBrowseTest : RenderScenes() {
    private val browse = HomeScreen.Tab.Browse()
    private fun source() = BrowseSourceScreen(app.sources[1].id, "eu.kanade.domain.source.interactor.POPULAR")
    private val ready = { mode(SourceMode.Ready) }

    /** Opens the menu that picks the source of the covers, from the line that names it. */
    private fun Window.tapCoverSource(): Boolean =
        nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == CoverSourceTag }
            ?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke() ?: false

    /** Browse with that menu open. */
    private fun options() = tab(browse).apply { settleImages(); check(tapCoverSource()) { "No line names the source of the covers" }; settle(30) }

    private fun longName() = SampleSource("Aardvark Archive of Collected and Translated Serial Comics", "en", 8, app.art)
    private fun only(vararg sources: SampleSource) {
        // Another scene's covers may still be kept for these sources, and the models of its screens.
        app.forgetScreens()
        app.installSources(sources.toList())
    }

    @Test
    fun render() = render(
        listOf(
            Scene("browse", main = true) { tab(browse) },
            Scene("browse-source-options", LightDark + Look.LargestText, waitForImages = false) { options() },
            // The line and its menu with a name that does not fit, and with nothing else to pick.
            Scene("browse-source-long", LightDark + Look.LargestText, undo = { app.installSources() }) { only(longName()); tab(browse) },
            Scene("browse-source-long-options", LightDark + Look.LargestText, waitForImages = false, undo = { app.installSources() }) {
                only(longName()); options()
            },
            Scene("browse-source-one", LightDark, undo = { app.installSources() }) { only(app.sources[2]); tab(browse) },
            Scene("browse-source-one-options", LightDark, waitForImages = false, undo = { app.installSources() }) { only(app.sources[2]); options() },
            Scene("browse-second", LightDark) { tab(browse).apply { settleImages(); swipe(1f) } },
            Scene("browse-swipe", LightDark, waitForImages = false) { tab(browse).apply { settleImages(); swipe(0.45f, lift = false) } },
            Scene("browse-scrolled", LightDark) { tab(browse).apply { settleImages(); scroll() } },
            Scene("source", main = true) { screen(source()) },
            Scene("search", main = true) { screen(GlobalSearchScreen("river")) },
        ) + listOf(SourceMode.Loading, SourceMode.Failing, SourceMode.Empty).flatMap { state ->
            val suffix = when (state) { SourceMode.Loading -> "loading"; SourceMode.Failing -> "error"; else -> "empty" }
            listOf(
                Scene("browse-$suffix", LightDark + Look.LargestText, undo = ready) { mode(state); tab(browse) },
                Scene("source-$suffix", Light, undo = ready) { mode(state); screen(source()) },
                Scene("search-$suffix", Light, undo = ready) { mode(state); screen(GlobalSearchScreen("river")).apply { settle(40) } },
            )
        } + Scene("browse-no-sources", Light, undo = { app.installSources() }) { app.installSources(emptyList()); tab(browse) },
    )
}
