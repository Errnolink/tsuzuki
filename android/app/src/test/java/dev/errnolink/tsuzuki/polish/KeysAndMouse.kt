package dev.errnolink.tsuzuki.polish

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import org.robolectric.shadows.ShadowDialog

/** The window in front, a sheet's before the activity's. */
private fun Window.front(): android.view.Window =
    ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.takeIf { it.decorView.width > 0 } ?: activity.window

private fun Window.dispatch(event: KeyEvent): Boolean =
    ShadowDialog.getLatestDialog()?.takeIf { it.isShowing && it.window === front() }?.dispatchKeyEvent(event) ?: activity.dispatchKeyEvent(event)

/** What Android does with a key: the window first, and a direction nobody used moves the focus. */
internal fun Window.key(code: Int, direction: Int = 0) {
    val root = front().decorView
    val host = View::class.java.getMethod("getViewRootImpl").invoke(root)
    host.javaClass.getDeclaredMethod("ensureTouchModeLocally", Boolean::class.java).apply { isAccessible = true }.invoke(host, false)
    settle(2)
    if (!dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) && direction != 0) {
        val from = root.findFocus()
        if (from == null) root.restoreDefaultFocus() else from.focusSearch(direction)?.takeIf { it !== from }?.requestFocus(direction)
    }
    dispatch(KeyEvent(KeyEvent.ACTION_UP, code))
    settle(4)
}

internal fun Window.tab() = key(KeyEvent.KEYCODE_TAB, View.FOCUS_FORWARD)

/** The mouse, over [at] in pixels; [wheel] turns it by that many notches, down when negative. */
internal fun Window.mouse(at: Offset, wheel: Float = 0f) {
    val now = SystemClock.uptimeMillis()
    val pointer = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { x = at.x; y = at.y; if (wheel != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, wheel) })
    fun send(action: Int) {
        val event = MotionEvent.obtain(now, now, action, 1, pointer, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        front().decorView.dispatchGenericMotionEvent(event)
        event.recycle()
    }
    send(if (wheel != 0f) MotionEvent.ACTION_SCROLL else MotionEvent.ACTION_HOVER_MOVE)
    settle(if (wheel != 0f) 20 else 6)
}
