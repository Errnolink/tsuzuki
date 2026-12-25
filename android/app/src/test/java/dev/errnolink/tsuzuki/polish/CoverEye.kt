package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Settings
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.robolectric.RuntimeEnvironment

/** The title whose cover is painted in one colour that nothing else has, so every frame tells where it is. */
internal const val EyeTitle = 21

/**
 * Looks at the finished picture of every frame and finds the cover of one title in it. It asks the app
 * nothing, so the same look fits any way of moving the cover.
 */
internal class CoverEye(val window: Window) {
    private val activity get() = window.activity as ComponentActivity

    /** What the last frame showed. */
    var seen: Rect? = null
        private set

    /** Called with every frame's picture. */
    var each: (Bitmap) -> Unit = {}

    fun frame(): Rect? {
        window.frame()
        // What the page loads comes from other threads, by the clock on the wall.
        Thread.sleep(8)
        val shot = window.shot()
        seen = find(shot)
        each(shot)
        shot.recycle()
        return seen
    }

    fun frames(count: Int): List<Rect?> = List(count) { frame() }

    private fun find(shot: Bitmap): Rect? {
        val pixels = IntArray(shot.width * shot.height)
        shot.getPixels(pixels, 0, shot.width, 0, 0, shot.width, shot.height)
        var left = shot.width; var top = shot.height; var right = -1; var bottom = -1
        for (y in 0 until shot.height) for (x in 0 until shot.width) {
            val c = pixels[y * shot.width + x]
            if (Color.red(c) < 250 || Color.green(c) > 6 || Color.blue(c) < 250) continue
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
        return if (right < 0) null else Rect(left.toFloat(), top.toFloat(), right + 1f, bottom + 1f)
    }

    /** The phone's setting for how fast animations run. Compose hears of a change only while a window is open. */
    fun pace(scale: Float) {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        window.settle(2)
    }

    fun touch(action: Int, at: Offset) = window.touch(action, listOf(at), settles = false)

    fun tap(at: Offset) {
        touch(MotionEvent.ACTION_DOWN, at)
        frame()
        touch(MotionEvent.ACTION_UP, at)
    }

    /** The system's back gesture from the left edge: one call is one frame. */
    fun backStart(at: Offset) = activity.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(at.x, at.y, 0f, BackEventCompat.EDGE_LEFT))

    fun backMove(at: Offset) {
        activity.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(at.x, at.y, (at.x / activity.window.decorView.width).coerceIn(0f, 1f), BackEventCompat.EDGE_LEFT))
        frame()
    }

    fun backDone() = activity.onBackPressedDispatcher.onBackPressed()

    fun backKept() = activity.onBackPressedDispatcher.dispatchOnBackCancelled()

    companion object {
        /** Before the first window opens. */
        fun paint() {
            val app = RuntimeEnvironment.getApplication() as RenderApplication
            val file = app.art.cover(EyeTitle, SampleTitles[EyeTitle].title)
            val cover = Bitmap.createBitmap(420, 630, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
            file.outputStream().use { cover.compress(Bitmap.CompressFormat.PNG, 100, it) }
            cover.recycle()
        }
    }
}
