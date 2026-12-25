package dev.errnolink.tsuzuki.perf

import android.annotation.TargetApi
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.roundToInt

/**
 * The refresh rate of the main window.
 *
 * Where the system does not say that the display supports adaptive refresh, the window asks once for the highest
 * rate and keeps it. Where it does, the window asks for that rate only while it draws ([MovingRate]), and forces it
 * as before while another window (a sheet, a dialog, the reader) has the focus: that window's movement is not seen here.
 */
class WindowRefreshRate(
    private val activity: ComponentActivity,
    private val screen: () -> Screen? = { currentScreen(activity) },
    private val log: (String) -> Unit = { PerfTimelineTracer.markStage("Refresh rate", it) },
) {
    /** The display the window is on. [supportsAdaptive] is asked only from Android 16 on, see [adaptiveAnswer]. */
    class Screen(val maxRate: Float, val supportsAdaptive: () -> Boolean)

    private val window: Window get() = activity.window

    var choice: RefreshRateChoice? = null
        private set
    internal var moving: MovingRate? = null
        private set
    private var forced = false

    fun start() {
        choose()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) followDisplay()
    }

    /** Before Android 16 this runs once. From then on again when a display changes, and acts only when adaptive refresh begins or ends. */
    internal fun choose() {
        val screen = screen() ?: return
        val next = RefreshRateChoice.of(screen.maxRate, adaptiveAnswer(ask = screen.supportsAdaptive))
        val last = choice
        if (next == last) return
        // Without adaptive refresh before or after, the window keeps what it asked for when it opened.
        if (last != null && last.way != RefreshRateWay.Adaptive && next.way != RefreshRateWay.Adaptive) return
        choice = next
        log("${next.way.name.lowercase()}, up to ${next.maxRate.roundToInt()} Hz: ${next.reason}")
        apply(next)
    }

    private fun apply(next: RefreshRateChoice) {
        moving?.stop()
        moving = null
        when (next.way) {
            RefreshRateWay.Forced -> force(next.maxRate)
            RefreshRateWay.Untouched -> if (forced) release()
            RefreshRateWay.Adaptive -> {
                moving = MovingRate(window.decorView as ViewGroup, next.maxRate, ::onFocus).also { it.start() }
                onFocus(window.decorView.hasWindowFocus())
            }
        }
    }

    private fun onFocus(focused: Boolean) {
        val adaptive = choice?.takeIf { it.way == RefreshRateWay.Adaptive } ?: return
        if (!focused) force(adaptive.maxRate) else if (forced) release()
    }

    private fun force(rate: Float) {
        if (forced && window.attributes.preferredRefreshRate == rate) return
        forced = true
        window.attributes = window.attributes.apply { preferredRefreshRate = rate }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) window.setFrameRatePowerSavingsBalanced(false)
    }

    private fun release() {
        forced = false
        window.attributes = window.attributes.apply { preferredRefreshRate = 0f }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) window.setFrameRatePowerSavingsBalanced(true)
    }

    private fun followDisplay() {
        val displays = activity.getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = choose()
            override fun onDisplayRemoved(displayId: Int) = choose()
            override fun onDisplayChanged(displayId: Int) = choose()
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                displays.unregisterDisplayListener(listener)
                moving?.stop()
                moving = null
            }
        })
    }
}

/**
 * Asks for [rate] with the frames that the window draws, and with no others.
 *
 * Compose asks for a high rate when something changes its place in the layout: lists, page turns. A spring that only
 * moves, scales or fades a graphics layer asks for nothing, and the system may then pick a middle rate. So one small
 * empty view redraws along with the window and asks for all of them.
 *
 * Redrawing that view orders one more frame. That frame is let through without asking, or the window would draw forever;
 * the system holds a request for longer than the frame between.
 */
internal class MovingRate(
    private val root: ViewGroup,
    private val rate: Float,
    private val onFocus: (Boolean) -> Unit,
) : ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnWindowFocusChangeListener {

    private val asking = View(root.context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) requestedFrameRate = rate
    }
    private var ownFrame = false

    fun start() {
        root.addView(asking, ViewGroup.LayoutParams(1, 1))
        root.viewTreeObserver.addOnPreDrawListener(this)
        root.viewTreeObserver.addOnWindowFocusChangeListener(this)
    }

    fun stop() {
        root.viewTreeObserver.removeOnPreDrawListener(this)
        root.viewTreeObserver.removeOnWindowFocusChangeListener(this)
        root.removeView(asking)
    }

    override fun onPreDraw(): Boolean {
        ownFrame = !ownFrame
        if (ownFrame) asking.invalidate()
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = onFocus(hasFocus)
}

private fun currentScreen(activity: ComponentActivity): WindowRefreshRate.Screen? {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.display
    } else {
        @Suppress("DEPRECATION")
        activity.windowManager.defaultDisplay
    } ?: return null
    val modes = display.supportedModes ?: return null
    return WindowRefreshRate.Screen(modes.maxOfOrNull { it.refreshRate } ?: display.refreshRate) { hasAdaptiveRefresh(display) }
}

/** Only asked from Android 16 on, see [adaptiveAnswer]. */
@TargetApi(Build.VERSION_CODES.BAKLAVA)
private fun hasAdaptiveRefresh(display: Display): Boolean = display.hasArrSupport()
