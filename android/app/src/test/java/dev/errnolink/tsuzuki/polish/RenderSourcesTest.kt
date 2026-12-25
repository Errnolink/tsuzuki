package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.Assume.assumeTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Blend's sources: on Browse, and the full list as icons and as rows. */
class RenderSourcesTest : RenderScenes() {
    private val browse = HomeScreen.Tab.Browse()
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)
    private val asList get() = Injekt.get<TsuzukiPreferences>().blendSourceList()
    private val reset = { asList.delete(); mode(SourceMode.Ready) }

    private fun home(count: Int, pinned: Int = 0, untrusted: List<String> = emptyList()): Window {
        app.showSources(count, pinned, untrusted)
        return tab(browse).apply { settleImages() }
    }

    private fun all(count: Int, pinned: Int, list: Boolean): Window {
        asList.set(list)
        return home(count, pinned).apply { check(tap("All sources")) { "No way to all sources" }; settle(20) }
    }

    @Test
    fun render() {
        assumeTrue("Only Blend has these pages", System.getProperty("polish.render") == "blend")
        render(
            listOf(1 to 0, 4 to 0, 11 to 2, 60 to 6).flatMap { (count, pinned) ->
                listOf(
                    Scene("sources-$count", looks, undo = reset) { home(count, pinned) },
                    Scene("sources-$count-down", looks, undo = reset) { home(count, pinned).apply { scroll() } },
                    Scene("sources-$count-grid", looks, undo = reset) { all(count, pinned, list = false) },
                    Scene("sources-$count-list", looks, undo = reset) { all(count, pinned, list = true) },
                )
            } + listOf(
                Scene("sources-11-down", listOf(Look.LargeText), undo = reset) { home(11, 2).apply { scroll() } },
                Scene("sources-end", looks, undo = reset) { home(11, 2).apply { scrollToEnd() } },
                Scene("sources-untrusted", looks, undo = reset) { home(4, untrusted = listOf("Night Market Scans")) },
                Scene("sources-untrusted-many", Light, undo = reset) { home(4, untrusted = listOf("Night Market", "Old Mill")) },
                Scene("sources-untrusted-only", Light, undo = reset) { home(0, untrusted = listOf("Night Market Scans")) },
                Scene("sources-untrusted-review", Light, undo = reset) { home(0, untrusted = listOf("Night Market Scans")).apply { check(tap("Review")) } },
                Scene("sources-failing", looks, undo = reset) { mode(SourceMode.Failing); home(4) },
                Scene("sources-empty", Light, undo = reset) { mode(SourceMode.Empty); home(4) },
                Scene("sources-loading", Light, undo = reset) { mode(SourceMode.Loading); home(4) },
                Scene("sources-none", looks, undo = reset) { home(0) },
                Scene("sources-local", looks, undo = reset) { app.showSources(11); app.installSources(emptyList()); tab(browse) },
                Scene("sources-options", LightDark, undo = reset) { home(4).apply { check(hold("Harbor Comics")) { "Nothing to hold" } } },
            ),
        )
    }
}
