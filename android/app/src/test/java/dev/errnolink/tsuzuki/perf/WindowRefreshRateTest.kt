package dev.errnolink.tsuzuki.perf

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.polish.ShadowDisplayContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDisplayManager
import java.time.Duration

/** What the main window asks for on each kind of display, and when that display changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [ShadowDisplayContext::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WindowRefreshRateTest {

    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val activity = controller.get()
    private val lines = mutableListOf<String>()

    private val adaptive = WindowRefreshRate.Screen(120f) { true }
    private val plain = WindowRefreshRate.Screen(120f) { false }
    private val sixty = WindowRefreshRate.Screen(60f) { false }
    private var screen = plain

    private fun open(content: () -> Unit = { activity.setContentView(View(activity)) }): WindowRefreshRate {
        controller.create()
        val rate = WindowRefreshRate(activity, screen = { screen }, log = { lines += it })
        rate.start()
        content()
        controller.start().resume().visible().windowFocusChanged(true)
        idle(500)
        return rate
    }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun Window.assertForced(rate: Float) {
        assertEquals(rate, attributes.preferredRefreshRate)
        assertFalse(isFrameRatePowerSavingsBalanced)
    }

    private fun Window.assertFree() {
        assertEquals(0f, attributes.preferredRefreshRate)
        assertTrue(isFrameRatePowerSavingsBalanced)
    }

    @After
    fun close() {
        controller.close()
    }

    @Test
    fun `no support forces the highest rate`() {
        val rate = open()
        activity.window.assertForced(120f)
        assertNull(rate.moving)
        assertEquals(listOf("forced, up to 120 Hz: the system says the display does not support adaptive refresh"), lines)
    }

    @Test
    @Config(sdk = [35])
    fun `a version that can not answer forces the highest rate, also after a change of display`() {
        screen = adaptive
        val rate = open()
        activity.window.assertForced(120f)
        screen = sixty
        ShadowDisplayManager.addDisplay("w400dp-h800dp")
        idle(100)
        activity.window.assertForced(120f)
        assertNull(rate.moving)
        assertEquals(listOf("forced, up to 120 Hz: this Android version can not say whether the display supports it"), lines)
    }

    @Test
    fun `the real display is read on Android 16`() = readsTheRealDisplay()

    @Test
    @Config(sdk = [35])
    fun `the real display is read on Android 15`() = readsTheRealDisplay()

    private fun readsTheRealDisplay() {
        controller.create()
        val rate = WindowRefreshRate(activity)
        rate.start()
        assertEquals(RefreshRateWay.Untouched, rate.choice?.way)
        assertEquals(60f, rate.choice?.maxRate)
    }

    @Test
    fun `support leaves the window free`() {
        screen = adaptive
        val rate = open()
        activity.window.assertFree()
        assertNotNull(rate.moving)
        assertEquals(listOf("adaptive, up to 120 Hz: the system says the display supports adaptive refresh"), lines)
    }

    @Test
    fun `with support the highest rate is forced while another window is in front`() {
        screen = adaptive
        open()
        controller.windowFocusChanged(false)
        activity.window.assertForced(120f)
        controller.windowFocusChanged(true)
        activity.window.assertFree()
        assertEquals(1, lines.size)
    }

    @Test
    fun `sixty hertz is left alone`() {
        screen = sixty
        open()
        activity.window.assertFree()
    }

    @Test
    fun `unfolding to an adaptive display and back`() {
        val rate = open()
        activity.window.assertForced(120f)

        screen = adaptive
        val id = ShadowDisplayManager.addDisplay("w800dp-h800dp")
        idle(100)
        activity.window.assertFree()
        assertNotNull(rate.moving)

        screen = plain
        ShadowDisplayManager.removeDisplay(id)
        idle(100)
        activity.window.assertForced(120f)
        assertNull(rate.moving)
        assertEquals(3, lines.size)
    }

    @Test
    fun `an external display of sixty hertz ends both ways of asking`() {
        screen = adaptive
        val rate = open()
        screen = sixty
        ShadowDisplayManager.addDisplay("w1280dp-h720dp")
        idle(100)
        activity.window.assertFree()
        assertNull(rate.moving)
    }

    @Test
    fun `between two displays without support the window keeps what it asked for`() {
        open()
        screen = WindowRefreshRate.Screen(90f) { false }
        ShadowDisplayManager.addDisplay("w1280dp-h720dp")
        idle(100)
        activity.window.assertForced(120f)
        assertEquals(1, lines.size)
    }

    @Test
    fun `a window at rest does not keep drawing because of the request`() {
        screen = adaptive
        val content = View(activity)
        open { activity.setContentView(content) }
        val frames = Frames()
        frames.settle()
        repeat(4) {
            content.invalidate()
            assertTrue(frames.ordered)
            var drawn = 0
            while (frames.ordered && drawn < 20) { frames.draw(); drawn++ }
            assertTrue("one change drew $drawn frames", drawn in 1..2)
        }
    }

    @Test
    fun `a spring on a graphics layer asks for the highest rate`() {
        screen = adaptive
        val rates = ratesOfASpring()
        assertTrue("asked for $rates", rates.zipWithNext().all { 120f in it.toList() })
    }

    /** Why [MovingRate] exists: when this fails, Compose has begun to ask by itself. */
    @Test
    fun `a spring on a graphics layer asks for nothing by itself`() {
        screen = sixty
        val rates = ratesOfASpring()
        assertTrue("asked for $rates", rates.all { it <= 0f })
        assertEquals("rate categories", setOf(0), categories)
    }

    /** What was asked for beside a rate: Android's categories, 0 for none. */
    private val categories = mutableSetOf<Int>()

    private fun ratesOfASpring(): List<Float> {
        val place = mutableFloatStateOf(0f)
        open {
            activity.setContent {
                Box(Modifier.graphicsLayer { translationX = place.floatValue }.size(40.dp).background(Color.Red))
            }
        }
        val frames = Frames()
        frames.settle()
        categories.clear()
        return List(12) {
            place.floatValue += 10f
            Snapshot.sendApplyNotifications()
            assertTrue("frame $it moved nothing", frames.ordered)
            frames.draw()
        }
    }

    /** Robolectric does not finish a window's draw, so this draws the views as Android's renderer does and reads what they asked for. */
    private inner class Frames {
        private val decor = activity.window.decorView
        private val root: Any = View::class.java.getMethod("getViewRootImpl").invoke(decor)!!
        private val asked = field(root.javaClass, "mPreferredFrameRate")
        private val category = field(root.javaClass, "mPreferredFrameRateCategory")
        private val scheduled = field(root.javaClass, "mTraversalScheduled")
        private val flags = field(View::class.java, "mPrivateFlags")
        private val recreate = field(View::class.java, "mRecreateDisplayList")

        val ordered: Boolean get() = scheduled.getBoolean(root)

        /** Draws one frame and returns the rate asked for, or -1. */
        fun draw(): Float {
            root.javaClass.getDeclaredMethod("unscheduleTraversals").apply { isAccessible = true }.invoke(root)
            asked.setFloat(root, -1f)
            category.setInt(root, 0)
            decor.viewTreeObserver.dispatchOnPreDraw()
            recreate.setBoolean(decor, flags.getInt(decor) and INVALIDATED != 0)
            flags.setInt(decor, (flags.getInt(decor) or DRAWN) and INVALIDATED.inv())
            View::class.java.getMethod("updateDisplayListIfDirty").invoke(decor)
            recreate.setBoolean(decor, false)
            categories += category.getInt(root)
            return asked.getFloat(root)
        }

        fun settle() {
            repeat(6) { draw() }
            assertFalse("still drawing", ordered)
        }

        private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
    }

    private companion object {
        const val DRAWN = 0x20
        const val INVALIDATED = Int.MIN_VALUE
    }
}
