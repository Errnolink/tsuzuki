package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.io.File
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** Browse with the story of the front cover closed, open and too long. */
class RenderBrowseStoryTest : RenderScenes() {
    private fun browse(start: String): Window {
        val front = SampleTitles.indexOfFirst { it.story.startsWith(start) }
        app.installSources(listOf(SampleSource("Quiet Press", "en", SampleTitles.lastIndex - front, app.art)))
        File(app.cacheDir, "listings").deleteRecursively()
        return tab(HomeScreen.Tab.Browse()).apply { settleImages() }
    }

    private fun Window.openStory(start: String, settles: Boolean = true) {
        val story = nodes().first { node -> node.label().any { it.startsWith(start) } }
        // Beside the cover it can be as long as it gets from the start.
        press(story.boundsInWindow.let { it.topLeft + androidx.compose.ui.geometry.Offset(it.width / 4, 20f) })
        if (settles) settle(20)
    }

    @Test fun stories() {
        val long = "Twelve years"
        val middle = "Every December"
        val undo = { app.installSources() }
        render(listOf(
            Scene("story-closed", Light, undo = undo) { browse(long) },
            Scene("story-open", listOf(Look.Light, Look.Dark, Look.LargestText), undo = undo) { browse(long).apply { openStory(long) } },
            Scene("story-whole", Light, undo = undo) { browse(middle).apply { openStory(middle) } },
            Scene("story-2x-closed", Light, undo = undo) { RuntimeEnvironment.setFontScale(2f); browse(long) },
            Scene("story-2x", LightDark, undo = undo) { RuntimeEnvironment.setFontScale(2f); browse(long).apply { openStory(long) } },
            Scene("story-rtl", Light, undo = undo) { RuntimeEnvironment.setQualifiers("+ar-ldrtl"); browse(long).apply { openStory(long) } },
            Scene("story-moves", Light, undo = undo) {
                browse(long).apply {
                    fun film(name: String) = repeat(6) { frame -> repeat(4) { frame() }; save(File(System.getProperty("polish.out"), "motion/$name-$frame.png")) }
                    openStory(long, settles = false); film("open"); settle(20)
                    openStory(long, settles = false); film("close"); settle(20)
                }
            },
        ))
    }
}
