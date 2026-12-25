package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** The settings page while it is searched, and how its header gets there. */
class RenderSettingsSearchTest : RenderScenes() {
    @Before fun lend() = lendPhoneParts()

    @After fun takeBack() = takePhonePartsBack()

    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun searching(words: String? = null) = settings().apply {
        check(tap("Search")) { "No search" }
        settle(40)
        words?.let(::type)
        settle(20)
    }

    /** The words are Arabic there, so the search is found by its place: the header's last button. */
    private fun rtl() = settings().apply {
        val button = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.boundsInWindow.let { at -> at.top < 90 * density && at.width in 40 * density..60 * density } }
            .minBy { it.boundsInWindow.left }
        button.config[SemanticsActions.OnClick].action!!.invoke()
        settle(40)
    }

    @Test
    fun search() = render(
        listOf(
            Scene("settings-search-closed", looks) { settings() },
            Scene("settings-search-open", looks) { searching() },
            Scene("settings-search-results", looks) { searching("backup") },
            Scene("settings-search-many", looks) { searching("a").apply { scrollPage(200f) } },
            Scene("settings-search-none", looks) { searching("qqqq") },
            Scene("settings-search-after", listOf(Look.Light, Look.Dark)) { searching("backup").apply { check(tap("Create backup", opensScreen = false)); settle(60) } },
            Scene("settings-search-same-page", listOf(Look.Light)) { searching("relative timestamps").apply { check(tap("Relative timestamps")); settle(60) } },
            Scene("settings-search-rtl", listOf(Look.Dark)) { RuntimeEnvironment.setQualifiers("+ar-ldrtl"); rtl() },
            Scene("settings-search-moves", listOf(Look.Dark)) {
                settings().apply {
                    if (activity.resources.configuration.screenWidthDp > 700) return@apply
                    val out = File(System.getProperty("polish.out"))
                    val name = activity.resources.configuration.run { "${screenWidthDp}x$screenHeightDp" }
                    check(tap("Search", settles = false))
                    strip(out.resolve("moves/$name-1-opens.png"), 9, every = 2, bottom = 300)
                    settle(40)
                    type("backup")
                    check(tapStart("Create backup", settles = false) || tap("Create backup", settles = false))
                    strip(out.resolve("moves/$name-2-result.png"), 9, every = 3, bottom = 300)
                    settle(40)
                    (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed()
                    strip(out.resolve("moves/$name-3-returns.png"), 9, every = 3, bottom = 300)
                    settle(40)
                    check(tap("Clear search"))
                    check(tap("Close search", settles = false))
                    strip(out.resolve("moves/$name-4-closes.png"), 9, every = 2, bottom = 300)
                    settle(40)
                    // The same way back without a search, to compare.
                    check(tap("Library"))
                    settle(40)
                    (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed()
                    strip(out.resolve("moves/$name-5-plain-return.png"), 9, every = 3, bottom = 300)
                    settle(40)
                }
            },
        ),
    )
}
