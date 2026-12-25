package dev.errnolink.tsuzuki.polish

import org.junit.Test
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Round 9: the unread button in the corner of library covers. Always in Blend. */
class RenderBlendLibraryCoversTest : RenderScenes() {
    private val dark = listOf(Look.Dark)
    private val large = listOf(Look.LargestText)

    private fun library(unread: Boolean = true, play: Boolean = true, separate: Boolean = false, columns: Int, mode: LibraryDisplayMode = LibraryDisplayMode.default): Window {
        libraryBadges(unread, play, separate, columns)
        Injekt.get<LibraryPreferences>().displayMode().set(mode)
        return Window.home().apply {
            settleImages()
            // The next chapters wait for the download cache, which takes its time in the first scene of a process.
            val limit = System.currentTimeMillis() + 60_000
            while (play && nodes().none { node -> node.label().any { "Resume next chapter" in it } }) {
                check(System.currentTimeMillis() < limit) { "no play button" }
                settle(5)
            }
        }
    }

    @Test fun libraryCovers() {
        app.unreadSamples()
        render(listOf(
            Scene("unread-2", LightDark) { library(columns = 2) },
            Scene("unread-3", LightDark) { library(columns = 3) },
            Scene("unread-5", dark) { library(columns = 5) },
            Scene("unread-2-large", large) { library(columns = 2) },
            Scene("unread-3-large", large) { library(columns = 3) },
            Scene("unread-5-large", large) { library(columns = 5) },
            Scene("unread-separate-2", LightDark) { library(separate = true, columns = 2) },
            Scene("unread-separate-3", LightDark + Look.LargestText) { library(separate = true, columns = 3) },
            Scene("unread-count-only", dark) { library(play = false, columns = 3) },
            Scene("unread-play-only", dark) { library(unread = false, columns = 3) },
            Scene("unread-covers-only", LightDark, undo = { Injekt.get<LibraryPreferences>().sourceBadge().delete() }) {
                Injekt.get<LibraryPreferences>().sourceBadge().set(true)
                library(columns = 3, mode = LibraryDisplayMode.CoverOnlyGrid)
            },
        ))
    }
}
