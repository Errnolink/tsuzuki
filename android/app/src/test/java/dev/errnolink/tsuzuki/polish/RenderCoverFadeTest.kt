package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.Test
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The top of the home pages over whatever scrolls under it. */
class RenderCoverFadeTest : RenderScenes() {
    private val display get() = Injekt.get<LibraryPreferences>().displayMode()

    private fun at(dp: Float, open: () -> Window): Window = open().apply { settleImages(); if (dp > 0f) scrollPage(dp) }

    private fun browse(): Window { app.showSources(11, pinned = 2); return tab(HomeScreen.Tab.Browse()) }

    private fun feed(): Window { fullFeed(); return tab(HomeScreen.Tab.Updates) }

    private fun history(): Window { fullHistory(); return tab(HomeScreen.Tab.History) }

    @Test
    fun render() = render(
        listOf(
            Scene("fade-library-rest", LightDark) { at(0f) { Window.home() } },
            Scene("fade-library-over", LightDark) { at(130f) { Window.home() } },
            Scene("fade-library-gap", LightDark) { at(240f) { Window.home() } },
            Scene("fade-library-list", LightDark, undo = { display.delete() }) { display.set(LibraryDisplayMode.List); at(130f) { Window.home() } },
            Scene("fade-browse-rest", LightDark) { at(0f, ::browse) },
            Scene("fade-browse-over", LightDark) { at(150f, ::browse) },
            Scene("fade-browse-leaving", LightDark) { at(445f, ::browse) },
            Scene("fade-browse-past", LightDark) { at(560f, ::browse) },
            Scene("fade-feed-rest", LightDark) { at(0f, ::feed) },
            Scene("fade-feed-over", LightDark) { at(130f, ::feed) },
            Scene("fade-feed-gap", LightDark) { at(310f, ::feed) },
            Scene("fade-feed-past", LightDark) { at(420f) { feed().apply { check(tap(SampleTitles[0].title)) } } },
            Scene("fade-history-rest", LightDark) { at(0f, ::history) },
            Scene("fade-history-over", LightDark) { at(130f, ::history) },
            Scene("fade-history-gap", LightDark) { at(230f, ::history) },
            Scene("fade-history-calendar", LightDark) { at(0f) { history().apply { check(tap("Today")) } } },
            Scene("fade-history-calendar-over", LightDark) { at(150f) { history().apply { check(tap("Today")) } } },
        ),
    )
}
