package dev.errnolink.tsuzuki.reader

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = Application::class, shadows = [DelayedCopy::class])
class ReaderOpeningSnapshotTest {
    @Test
    fun slowCopyOpensOnceWithoutRecyclingTheWritersDestination() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.window.decorView.layout(0, 0, 640, 960)
            ReaderOrigins.markActive(Rect(40f, 100f, 180f, 280f))
            ReaderTransition.open(activity, Intent("reader"))
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            assertEquals("reader", shadowOf(activity).nextStartedActivity.action)
            assertFalse(DelayedCopy.destination.isRecycled)
            DelayedCopy.listener.onPixelCopyFinished(PixelCopy.SUCCESS)
            assertTrue(DelayedCopy.destination.isRecycled)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }
}

@Implements(PixelCopy::class)
class DelayedCopy {
    companion object {
        lateinit var destination: Bitmap
        lateinit var listener: PixelCopy.OnPixelCopyFinishedListener

        @JvmStatic
        @Implementation
        fun request(window: Window, dest: Bitmap, callback: PixelCopy.OnPixelCopyFinishedListener, handler: Handler) {
            destination = dest
            listener = callback
        }
    }
}
