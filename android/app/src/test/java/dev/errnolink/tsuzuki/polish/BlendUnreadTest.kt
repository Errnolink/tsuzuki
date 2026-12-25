package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** The joined button on a library cover: its name, its size to touch, and what a tap and a hold do. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendUnreadTest {

    private fun Window.named(name: String): SemanticsNode? = nodes().firstOrNull { name in it.label() }

    @Test
    fun `the button resumes on a tap and leaves holding and selecting to the cover`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as RenderApplication
        val name = "7 unread chapters. Resume next chapter"
        unreadChapters(ReadingIds[0], 7)
        unreadChapters(ReadingIds[1], 0)
        Window.configure(Look.Light)
        libraryBadges(columns = 3)
        val window = Window.home()
        try {
            window.settleImages()
            // The next chapters come after a pause on the real clock, which cached covers no longer fill.
            repeat(100) { if (window.named(name) == null) { Thread.sleep(50); window.settle(1) } }

            val button = checkNotNull(window.named(name)) { "says the count and the action, not ${window.nodes().flatMap { it.label() }.filter { "unread" in it }}" }
            assertNotNull(button.config.getOrNull(SemanticsActions.OnClick))
            val bounds = button.boundsInWindow
            assertTrue("48 dp to touch", bounds.width >= 47.5f * window.density && bounds.height >= 47.5f * window.density)
            assertNull("nothing unread, no button", window.named("0 unread chapters. Resume next chapter"))
            val started = shadowOf(app)
            while (started.nextStartedActivity != null) Unit

            window.touch(MotionEvent.ACTION_DOWN, listOf(bounds.center))
            // The wait for a long press runs on the real clock, not on the harness's.
            Thread.sleep(600)
            window.settle(12)
            window.touch(MotionEvent.ACTION_UP, listOf(bounds.center))
            window.settle(20)
            assertNull("holding does not open the reader", started.nextStartedActivity)
            assertTrue("holding opens the cover's menu", window.tap("Select"))
            window.settle(20)

            assertNull("while selecting, the button is part of the cover", window.named(name))
            window.press(bounds.center)
            window.settle(20)
            assertNull("so a tap there selects", started.nextStartedActivity)
            assertNotNull("and with nothing selected the button is back", window.named(name))

            window.press(bounds.center)
            window.settle(20)
            assertEquals(ReaderActivity::class.java.name, started.nextStartedActivity?.component?.className)
        } finally {
            window.close()
        }
    }
}
