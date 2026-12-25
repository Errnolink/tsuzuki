package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test

/**
 * The menus of the rest of the app, open. For a change of the shared menu: draw them before and after
 * and compare the pictures dot by dot.
 */
class RenderOtherMenusTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun Window.open(label: String) = apply { check(tap(label)) { "no $label in ${nodes().flatMap { it.label() }.distinct()}" }; settle(20) }

    private fun library(vararg path: String) = Window.home().apply { settleImages(); path.forEach { open(it) } }

    private fun title(vararg path: String) = screen(MangaScreen(2)).apply { settleImages(); path.forEach { open(it) } }

    /** Every form a row of the shared menu has. */
    private fun rows() = Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).apply {
        (activity as ComponentActivity).setContent {
            TsuzukiTheme {
                Box(Modifier.fillMaxSize().background(TsuzukiTheme.colors.background).padding(top = 60.dp, start = 60.dp)) {
                    Box(Modifier.size(40.dp)) {
                        PullDownMenu(expanded = true, onDismissRequest = {}) {
                            PullDownMenuItem("Plain", {})
                            PullDownMenuItem("With a second line", {}, subtitle = "Second line")
                            PullDownMenuItem("Icon", {}, icon = TsuzukiIcons.Download)
                            PullDownMenuItem("Icon, chosen", {}, icon = TsuzukiIcons.Download, selected = true)
                            PullDownMenuItem("Icon, not chosen", {}, icon = TsuzukiIcons.Download, selected = false)
                            PullDownMenuItem("Chosen", {}, selected = true)
                            PullDownMenuItem("On", {}, selected = true, toggle = true)
                            PullDownMenuItem("Off", {}, selected = false, toggle = true)
                            PullDownMenuItem("Warning", {}, icon = TsuzukiIcons.Download, selected = true, destructive = true)
                            PullDownMenuItem("Asleep", {}, icon = TsuzukiIcons.Download, enabled = false)
                            PullDownMenuItem("Own icon", {}, iconContent = { Box(Modifier.size(20.dp).background(TsuzukiTheme.colors.accent)) }, selected = true)
                        }
                    }
                }
            }
        }
        settle(40)
    }

    @Test
    fun render() = render(
        listOf(
            Scene("menu-rows", looks, waitForImages = false) { rows() },
            Scene("menu-library", looks) { library("Menu") },
            Scene("menu-library-filter", looks) { library("Filter") },
            Scene("menu-library-sort", LightDark) { library("Filter", "Sort") },
            Scene("menu-library-more", LightDark) { library("Filter", "More filters") },
            Scene("menu-title-download", looks) { title("Download chapters") },
            Scene("menu-title-chapters", looks) { title("Filter and sort chapters") },
            Scene("menu-title-show", LightDark) { title("Filter and sort chapters", "Show") },
            Scene("menu-downloads", LightDark, undo = ::forgetDownloads) { queueDownloads(running = true); screen(DownloadQueueScreen).open("More download actions") },
            Scene("menu-downloads-sort", LightDark, undo = ::forgetDownloads) { queueDownloads(running = true); screen(DownloadQueueScreen).open("More download actions").open("Sort") },
            Scene("menu-source", LightDark) { app.showSources(4); tab(HomeScreen.Tab.Browse()).apply { settleImages(); check(hold("Harbor Comics")) } },
            Scene("menu-value", LightDark) { settings("Library").apply { check(reveal("Default category")); open("Default category") } },
        ),
    )
}
