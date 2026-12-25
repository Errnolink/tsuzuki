package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.Search
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.shell.DeclareShellTop
import dev.errnolink.tsuzuki.ui.shell.LocalShellTopOwner
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.ShellTopControlRow
import dev.errnolink.tsuzuki.ui.shell.ShellTopControls
import eu.kanade.tachiyomi.ui.main.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A button at the top looks the same after a new composition and still does what the page last gave it. */
class TopButtonNewestActionTest : RenderScenes() {
    private val key = "top-button-test"

    @After
    fun forget() {
        ShellTopControls.declarations.remove(key)
    }

    @Test
    fun `a button at the top runs its newest action`() {
        Window.configure(Look.Light)
        val done = mutableListOf<String>()
        var round by mutableIntStateOf(0)
        // One list that comes back after another took its place.
        val first = listOf(action(0, done))
        val window = Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN))
        (window.activity as ComponentActivity).setContent {
            TsuzukiTheme(dark = false) {
                val now = round
                CompositionLocalProvider(LocalShellTopOwner provides key) {
                    DeclareShellTop(
                        title = "Page",
                        navigateUp = { done += "back $now" },
                        backLabel = "Leave",
                        actions = (if (now % 2 == 0) first else listOf(action(now, done))) +
                            ShellTopAction("More", TsuzukiIcons.Search, {}, menu = listOf(PullDownAction("Row") { done += "row $now" })),
                    )
                }
                ShellTopControlRow(key, null, moving = false, progress = { 1f })
            }
        }
        window.withPopups = true
        try {
            window.settle(40)
            val shown = ShellTopControls.declarations.getValue(key).actions
            for ((next, expected) in listOf(0 to 0, 1 to 1, 2 to 0, 3 to 3)) {
                round = next
                window.settle(20)
                for (label in listOf("Do", "Leave", "More", "Row")) assertTrue("$label can be tapped", window.tap(label))
                assertEquals(listOf("do $expected", "back $next", "row $next"), done.toList())
                done.clear()
            }
            assertSame("the header is not drawn anew for it", shown, ShellTopControls.declarations.getValue(key).actions)
        } finally {
            window.close()
        }
    }

    private fun action(round: Int, done: MutableList<String>) = ShellTopAction("Do", TsuzukiIcons.Search, { done += "do $round" })
}
