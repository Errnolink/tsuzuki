package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import cafe.adriel.voyager.core.screen.Screen
import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The title page with its folding Continue, Browse with and without a story, and the way back to today in History. Always in Blend. */
class RenderPagesTest : RenderScenes() {
    private fun scene(name: String, looks: List<Look> = LightDark, waits: Boolean = true, open: () -> Window) =
        Scene(name, looks, waitForImages = waits, undo = { ContinueFoldMemory.set(false); app.installSources() }) {
            ContinueFoldMemory.set(false)
            open()
        }

    private fun title(screen: Screen = MangaScreen(2)) = screen(screen).apply { settleImages() }

    private fun Window.continueButton() = nodes().first { node ->
        node.label().any { it.startsWith("Continue") } && node.config.getOrNull(SemanticsActions.OnClick) != null
    }.boundsInWindow

    /** Browse whose first cover is [front]: the other sources keep their own. */
    private fun browse(front: String): Window {
        val first = SampleSource("Lantern Library", "en", SampleTitles.lastIndex - SampleTitles.indexOfFirst { it.title.startsWith(front) }, app.art)
        app.installSources(listOf(first) + app.sources.drop(1))
        File(app.cacheDir, "listings").deleteRecursively()
        Injekt.get<SourcePreferences>().lastUsedSource().set(first.id)
        return tab(HomeScreen.Tab.Browse()).apply { settleImages() }
    }

    private fun history(back: Int): Window = tab(HomeScreen.Tab.History).apply {
        settleImages()
        check(tap("Today"))
        repeat(back) { check(tap("Previous month")) }
    }

    @Test
    fun render() {
        sql("DELETE FROM history", "history")
        for (ago in 0..70) if (ago % 4 != 1) {
            val time = LocalDate.now().minusDays(ago.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN ${30 + ago * 16} AND ${31 + ago * 16 + ago % 13}", "history")
        }
        render(
            listOf(
                scene("title-open", LightDark + Look.LargestText) { title() },
                scene("title-half") {
                    title().apply { continueButton().let { drag(it.center, it.center.copy(x = it.center.x - (it.width - it.height) * 0.5f), lift = false) }; settle(4) }
                },
                scene("title-folded") { title().apply { continueButton().let { drag(it.center, it.center.copy(x = it.left - it.width / 2)) }; settle() } },
                scene("browse-story", LightDark + Look.LargestText) { browse("I Retired") },
                scene("browse-no-story") { browse("Snowmelt") },
                scene("browse-scrolled") { browse("I Retired").apply { scroll() } },
                scene("history-other-month", LightDark + Look.LargestText) { history(1) },
                scene("history-this-month") { history(0) },
            ),
        )
    }
}
