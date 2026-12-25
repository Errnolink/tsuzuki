package dev.errnolink.tsuzuki.polish

import org.junit.Test

/** Security needs AndroidKeyStore and Advanced needs an EGL context; the JVM has neither, so those two pages are not rendered. */
class RenderSettingsTest : RenderScenes() {
    @Test
    fun render() = render(
        listOf(Scene("settings", main = true) { settings() }) +
            SettingsPages.map { (name, row) -> Scene(name) { settings(row) } },
    )
}
