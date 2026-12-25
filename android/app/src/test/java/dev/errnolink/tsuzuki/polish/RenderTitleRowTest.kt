package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.BookOpen
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.Link
import dev.errnolink.tsuzuki.designsystem.ListChecks
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.preference.DetailsHeader
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import dev.errnolink.tsuzuki.ui.details.FoldAction
import dev.errnolink.tsuzuki.ui.details.FoldActionSegment
import dev.errnolink.tsuzuki.ui.details.FoldingContinue
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The joined row of the title page: open, under the finger and folded, with large text and right to left. Always in Blend. */
class RenderTitleRowTest : RenderScenes() {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    private fun scene(name: String, looks: List<Look> = LightDark, folded: Boolean = false, id: Long = 2, before: () -> Unit = {}, then: Window.() -> Unit = {}) =
        Scene(name, looks, undo = { ContinueFoldMemory.set(false); preferences.detailsHeader().delete() }) {
            ContinueFoldMemory.set(folded)
            before()
            screen(MangaScreen(id)).apply { settleImages(); then() }
        }

    private fun Window.pullHalf() {
        val open = nodes().first { it.config.getOrNull(SemanticsActions.OnLongClick)?.label == "Make Continue smaller" }.boundsInWindow
        drag(open.center, open.center.copy(x = open.center.x - open.width * 0.35f), lift = false)
        settle(4)
    }

    private val twice = { RuntimeEnvironment.setFontScale(2f) }
    private val arabic = { RuntimeEnvironment.setQualifiers("+ar-ldrtl") }

    /** What the samples do not have: a tracked title, and words too long for the line at every text size. */
    private fun parts(): Window {
        return Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).apply {
            (activity as ComponentActivity).setContent {
                TsuzukiTheme(dark = activity.resources.configuration.isNightModeActive) {
                    Column(
                        Modifier.fillMaxSize().background(TsuzukiTheme.colors.background).padding(start = 48.dp, end = 16.dp, top = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        for ((words, scale) in listOf("Start" to 1f, "No matching chapters" to 1f, "No matching chapters" to 1.5f, "No matching chapters" to 2f)) {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                                val icons = listOf(TsuzukiIcons.BookmarkFilled, TsuzukiIcons.ListChecks, TsuzukiIcons.Link, TsuzukiIcons.BookOpen)
                                val accent = TsuzukiTheme.colors.accent
                                FoldingContinue(
                                    words, words, {},
                                    icons.mapIndexed { i, icon -> FoldAction(i) { FoldActionSegment(it, icon, "$i", {}, active = i < 2, checked = i == 1) } },
                                    words == "Start", { accent }, "", JoinedFold("fold", "unfold"), {}, Modifier.widthIn(max = 380.dp),
                                )
                            }
                        }
                    }
                }
            }
            settle()
        }
    }

    @Test
    fun render() = render(
        listOf(
            scene("row-open", LightDark + Look.LargestText),
            scene("row-half") { pullHalf() },
            scene("row-folded", LightDark + Look.LargestText, folded = true),
            scene("row-open-2x", before = twice),
            scene("row-folded-2x", folded = true, before = twice),
            scene("row-rtl", before = arabic),
            scene("row-rtl-folded", folded = true, before = arabic),
            scene("row-start", id = 9),
            scene("row-never-read", id = 9, before = { sql("UPDATE chapters SET read = 0, last_page_read = 0 WHERE manga_id = 9", "chapters") }),
            Scene("row-parts", LightDark, undo = { ContinueFoldMemory.set(false) }) { parts() },
            scene("row-large-cover", before = { preferences.detailsHeader().set(DetailsHeader.CENTERED) }),
        ),
    )
}
