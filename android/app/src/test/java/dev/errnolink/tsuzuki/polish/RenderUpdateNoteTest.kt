package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.settings.TsuzukiAboutScreen
import dev.errnolink.tsuzuki.update.AppUpdateChecker
import dev.errnolink.tsuzuki.update.CheckResult
import io.mockk.coEvery
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import org.junit.Test

/** "Check for updates" when the newest release is for a newer Android. */
class RenderUpdateNoteTest : RenderScenes() {
    @Test
    fun updateNote() = render(
        listOf(
            Scene("about-needs-newer-android", listOf(Look.Light, Look.Dark, Look.LargestText), undo = { unmockkConstructor(AppUpdateChecker::class) }) {
                mockkConstructor(AppUpdateChecker::class)
                coEvery {
                    anyConstructed<AppUpdateChecker>().checkForUpdate(any(), any(), any(), any(), any(), any())
                } returns CheckResult.NeedsNewerAndroid("0.5.0", 29)
                screen(TsuzukiAboutScreen).apply { check(tap("Check for updates")); settle(40) }
            },
        ),
    )
}
