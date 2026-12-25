package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ehentai.EhImageLimits
import dev.errnolink.tsuzuki.extension.builtInEhSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.source.ExhPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Test
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RenderEhSettingsTest : RenderScenes() {
    private val preferences get() = Injekt.get<ExhPreferences>()

    @Test
    fun ehSettings() = render(
        listOf(
            Scene("eh-settings-images", LightDark, undo = ::undo) { open("Load original files") },
            Scene("eh-settings-watched", LightDark, undo = ::undo) { open("Search for watched tags") },
            Scene("eh-settings-limit", LightDark, undo = ::undo) {
                mockkStatic("dev.errnolink.tsuzuki.extension.EhSourceRegistrationKt")
                val site = mockk<EHentai> { coEvery { getImageLimits() } returns EhImageLimits.Count(1234, 5000, 3, 1200) }
                every { any<SourceManager>().builtInEhSource(any(), any()) } returns site
                open("Image limit").apply { tap("Image limit"); settle(40) }
            },
            Scene("eh-settings-pause", LightDark, undo = ::undo) {
                open("Pause between requests").apply { tap("Pause between requests"); settle(40) }
            },
        ),
    )

    private fun open(row: String): Window {
        preferences.isHentaiEnabled().set(true)
        preferences.enableExhentai().set(true)
        // The note of the first start would cover the page
        preferences.exhShowSettingsUploadWarning().set(false)
        return settings().apply {
            check(reveal("E-Hentai")) { "No settings row E-Hentai" }
            check(tap("E-Hentai", opensScreen = true)) { "The settings row E-Hentai does not open" }
            settle(20)
            check(reveal(row)) { "No row $row" }
            // Laid out is not yet on screen: a third of the way down leaves room for a menu
            scrollPage((words { it == row }.first().bottom - activity.window.decorView.height / 3f) / density)
            settle(20)
        }
    }

    private fun undo() {
        preferences.isHentaiEnabled().delete()
        preferences.enableExhentai().delete()
        preferences.exhShowSettingsUploadWarning().delete()
        unmockkStatic("dev.errnolink.tsuzuki.extension.EhSourceRegistrationKt")
    }
}
