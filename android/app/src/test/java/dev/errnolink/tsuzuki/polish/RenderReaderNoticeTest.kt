package dev.errnolink.tsuzuki.polish

import android.view.accessibility.AccessibilityManager
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import org.junit.Test
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import tachiyomi.i18n.MR

/** A notice over the page four seconds after it came, for a reader who asked the system for more time. */
class RenderReaderNoticeTest : RenderScenes() {
    private fun timeToTakeAction(millis: Int) {
        ReflectionHelpers.setField(app.getSystemService(AccessibilityManager::class.java), "mNonInteractiveUiTimeout", millis)
    }

    @Test
    fun notice() = render(
        listOf(false, true).map { menus ->
            Scene(
                if (menus) "notice-controls" else "notice-page",
                looks = listOf(Look.Light, Look.Dark, Look.LargestText),
                waitForImages = false,
                undo = { timeToTakeAction(0) },
            ) {
                timeToTakeAction(60_000)
                reader(2, 98, menus = menus).apply {
                    settleImages()
                    ReflectionHelpers.callInstanceMethod<Unit>(
                        activity as ReaderActivity,
                        "showReaderNotice",
                        ClassParameter.from(StringResource::class.java, MR.strings.right_to_left_viewer),
                    )
                    val end = System.nanoTime() + 4_000_000_000L
                    while (System.nanoTime() < end) settle(1)
                }
            }
        },
    )
}
