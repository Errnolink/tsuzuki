// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): eu/kanade/tachiyomi/ui/reader/viewer/ReaderKeyNavigation.kt
package dev.errnolink.tsuzuki.reader.engine.viewer

import android.view.KeyEvent

object ReaderKeyNavigation {
    /**
     * Resolves whether a key event navigates to the next chapter in reading order (true) or the
     * previous chapter in reading order (false). Returns null if the key code is not a chapter
     * navigation shortcut.
     */
    fun resolveAdjacentDirection(keyCode: Int, isRtl: Boolean): Boolean? {
        return when (keyCode) {
            KeyEvent.KEYCODE_N -> true
            KeyEvent.KEYCODE_P -> false
            KeyEvent.KEYCODE_L -> isRtl
            KeyEvent.KEYCODE_R -> !isRtl
            else -> null
        }
    }

    /**
     * Reader navigation keys (arrows, page up/down, volume, N/P/L/R) must yield to Compose focus
     * traversal whenever controls, dialogs, sheets, or in-window overlays are open.
     */
    fun shouldInterceptNavigationKey(
        menuVisible: Boolean,
        dialogOpen: Boolean,
        overlayOpen: Boolean,
        ehUtilsVisible: Boolean = false,
        initialErrorVisible: Boolean = false,
    ): Boolean = !menuVisible && !dialogOpen && !overlayOpen && !ehUtilsVisible && !initialErrorVisible

    /**
     * Page-turn keys trigger on [KeyEvent.ACTION_DOWN] (including repeats while held) so holding
     * an arrow or page key flips continuously, while chapter shortcuts fire once on initial press.
     */
    fun shouldTriggerAction(action: Int, repeatCount: Int, allowRepeat: Boolean): Boolean {
        if (action != KeyEvent.ACTION_DOWN) return false
        return allowRepeat || repeatCount == 0
    }

    /**
     * On Android, [android.view.MotionEvent.AXIS_VSCROLL] is positive when scrolling up (previous)
     * and negative when scrolling down (next).
     */
    fun isMouseWheelForward(vscroll: Float): Boolean = vscroll < 0f

    /** Positive scroll delta moves down (forward) in Compose LazyColumn. */
    fun webtoonScrollDelta(vscroll: Float, viewportHeightPx: Int): Float =
        -vscroll * (viewportHeightPx * 3 / 4)
}
