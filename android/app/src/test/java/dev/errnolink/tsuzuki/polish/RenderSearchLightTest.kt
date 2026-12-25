package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The open search field against the page and against what scrolls under it, wherever the app has one. */
class RenderSearchLightTest : RenderScenes() {
    @Before fun lend() = lendPhoneParts()

    @After fun takeBack() = takePhonePartsBack()

    private fun Window.search(words: String? = null) = apply {
        val button = nodes().firstOrNull { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick) != null && node.label().any { it.startsWith("Search") }
        }
        checkNotNull(button) { "No search: ${nodes().flatMap { it.label() }.take(60)}" }
        button.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke()
        settle(40)
        words?.let {
            nodes().last { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText) != null }
                .config[androidx.compose.ui.semantics.SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString(it))
            settle(40)
        }
    }

    private val looks = LightDark + Look.LargestText

    @Test
    fun light() = render(
        listOf(
            Scene("light-settings", looks) { settings().apply { check(tap("Search")); settle(40) } },
            Scene("light-settings-scrolled", looks) { settings().apply { check(tap("Search")); settle(40); type("a"); scrollPage(200f) } },
            Scene("light-library", looks) { tab(HomeScreen.Tab.Library()).search("") },
            Scene("light-library-empty", Light) { tab(HomeScreen.Tab.Library()).search("qqqq") },
            Scene("light-browse", looks) { tab(HomeScreen.Tab.Browse()).search() },
            Scene("light-global", looks) { screen(GlobalSearchScreen("river")) },
        ),
    )
}
