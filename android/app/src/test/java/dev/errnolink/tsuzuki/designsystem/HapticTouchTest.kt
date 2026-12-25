package dev.errnolink.tsuzuki.designsystem

import android.content.Intent
import android.provider.Settings
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.ShadowDisplayContext
import dev.errnolink.tsuzuki.polish.ShadowPathIterator
import dev.errnolink.tsuzuki.polish.Window
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy

/** One touch gives one pulse, and the whole app keeps one listener on the system's touch feedback setting. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HapticTouchTest {
    private val pulses = mutableListOf<String>()
    private var window: Window? = null

    @After
    fun tearDown() {
        window?.close()
    }

    @Test
    fun `holding for a menu gives one pulse`() {
        show {
            ContextMenu("Cover", listOf(ContextMenuAction("Open", onClick = {})), onClick = {}) {
                Box(Modifier.fillMaxWidth().height(80.dp))
            }
        }
        touch(MotionEvent.ACTION_DOWN, 100f, 60f)
        // Compose counts the hold on the real clock here.
        Thread.sleep(700)
        frames(10)
        touch(MotionEvent.ACTION_UP, 100f, 60f)
        frames(10)
        assertEquals(listOf(SELECT), pulses)
    }

    @Test
    fun `opening a list of choices gives one pulse`() {
        show {
            PopUpButton("a", listOf(PopUpItem("a", "First"), PopUpItem("b", "Second")), onSelect = {})
        }
        touch(MotionEvent.ACTION_DOWN, 60f, 60f)
        frames(3)
        touch(MotionEvent.ACTION_UP, 60f, 60f)
        frames(10)
        assertEquals(listOf(SELECT), pulses)
    }

    @Test
    fun `a slider ticks once for each step even when the owner answers late`() {
        val steps = linkedSetOf<Int>()
        // The owner's value never moves, as with a setting that is saved in the background.
        show { SliderRow("Columns", 0, "0", 0..10, true, onChange = { steps += it }, showHeader = false) }
        val y = 60f
        touch(MotionEvent.ACTION_DOWN, 90f, y)
        frames(2)
        steps.clear()
        pulses.clear()
        var x = 90f
        while (x < 700f) {
            x += 8f
            touch(MotionEvent.ACTION_MOVE, x, y)
        }
        touch(MotionEvent.ACTION_UP, x, y)
        frames(10)
        // The press itself already chose the first step.
        assertEquals("steps $steps", steps.size - 1, pulses.size)
        assertEquals(setOf(DETENT), pulses.toSet())
    }

    @Test
    fun `many windows share one listener on the touch feedback setting`() {
        val app = RuntimeEnvironment.getApplication()
        val uri = Settings.System.getUriFor(Settings.System.HAPTIC_FEEDBACK_ENABLED)
        val before = shadowOf(app.contentResolver).getContentObservers(uri).size
        repeat(50) { Haptics.of(app) }
        val added = shadowOf(app.contentResolver).getContentObservers(uri).size - before
        println("MEASURE listeners left after 50 windows: $added")
        assertEquals(1, added)
    }

    private fun show(content: @Composable () -> Unit) {
        Window.configure(Look.Light)
        window = Window.open(ComponentActivity::class.java, Intent())
        val haptics = recordingHaptics()
        val android = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { pulses += "Android's own" }
        }
        (window!!.activity as ComponentActivity).setContent {
            TsuzukiTheme(reducedMotion = false) {
                CompositionLocalProvider(LocalHaptics provides haptics, LocalHapticFeedback provides android) { content() }
            }
        }
        window!!.settle(5)
        pulses.clear()
    }

    private fun touch(action: Int, x: Float, y: Float) = window!!.touch(action, listOf(Offset(x, y)))

    private fun frames(count: Int) = window!!.settle(count)

    /** The real [Haptics] on a vibrator that only writes down what it was asked to play. */
    private fun recordingHaptics(): Haptics {
        val gatewayType = Class.forName("dev.errnolink.tsuzuki.designsystem.VibratorGateway")
        val gateType = Class.forName("dev.errnolink.tsuzuki.designsystem.HapticGate")
        val gateway = Proxy.newProxyInstance(gatewayType.classLoader, arrayOf(gatewayType)) { _, method, args ->
            when (method.name) {
                "getSdkInt" -> 30
                "getAvailable", "getAmplitudeControl" -> true
                "primitivesSupported" -> false
                "vibrate" -> { pulses += args[0].toString(); null }
                else -> null
            }
        }
        val gate = Proxy.newProxyInstance(gateType.classLoader, arrayOf(gateType)) { _, _, _ -> true }
        val constructor = Haptics::class.java.declaredConstructors.first { it.parameterCount == 3 }
        return constructor.newInstance(gateway, gate, null) as Haptics
    }

    private companion object {
        const val SELECT = "Waveform(timingsMs=[0, 7, 18, 13], amplitudes=[0, 42, 0, 153])"
        const val DETENT = "Waveform(timingsMs=[0, 7], amplitudes=[0, 28])"
    }
}
