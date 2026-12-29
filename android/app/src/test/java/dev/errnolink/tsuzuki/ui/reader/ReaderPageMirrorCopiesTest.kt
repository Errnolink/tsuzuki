package dev.errnolink.tsuzuki.ui.reader

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.view.PixelCopy
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.ShadowDisplayContext
import dev.errnolink.tsuzuki.polish.ShadowPathIterator
import dev.errnolink.tsuzuki.polish.Window as Phone
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class, CountedCopy::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderPageMirrorCopiesTest {
    private var pageKey by mutableStateOf(ReaderPage(0))
    private var active by mutableStateOf(true)
    private var covered by mutableStateOf(false)
    private val stage = ReaderStageState()

    @Before
    fun forget() {
        CountedCopy.copies.clear()
        CountedCopy.times.clear()
        CountedCopy.controls = null
    }

    private lateinit var phone: Phone

    /** Waits by the clock on the wall, as the pauses between the copies do. */
    private fun pass(millis: Long, until: () -> Boolean = { false }) {
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end && !until()) {
            phone.frame()
            Thread.sleep(4)
        }
    }

    private fun copied(count: Int) {
        pass(10_000) { CountedCopy.copies.size >= count }
        assertEquals(count, CountedCopy.copies.size)
    }

    private fun withMirror(check: (ComponentActivity) -> Unit) {
        Phone.configure(Look.Light)
        phone = Phone.open(ComponentActivity::class.java, Intent())
        try {
            val activity = phone.activity as ComponentActivity
            activity.setContent {
                TsuzukiTheme(reducedMotion = true) {
                    ReaderPageMirror(
                        activity.window, activity.window.decorView, rememberGlassContext(), active, pageKey, true, stage, covered, Modifier.fillMaxSize(),
                    )
                }
            }
            copied(1)
            check(activity)
        } finally {
            phone.close()
        }
    }

    @Test
    fun aPageIsCopiedAtOnceAndTwiceMoreWhileItSettles() = withMirror {
        copied(3)
        val (first, second, third) = CountedCopy.times
        assertTrue("second after ${second - first} ms", second - first >= 340)
        assertTrue("third after ${third - first} ms", third - first >= 1_190)
        pass(1_500)
        assertEquals(3, CountedCopy.copies.size)
        assertTrue(CountedCopy.copies.all { maxOf(it.width, it.height) <= 1024 })
    }

    @Test
    fun aNewPageOrClosedControlsEndThePendingCopies() = withMirror {
        Snapshot.withMutableSnapshot { pageKey = ReaderPage(1) }
        copied(4)
        assertTrue("only the new page is copied again", CountedCopy.times[3] - CountedCopy.times[1] >= 1_190)
        Snapshot.withMutableSnapshot { pageKey = ReaderPage(2) }
        copied(5)
        Snapshot.withMutableSnapshot { active = false }
        pass(1_500)
        assertEquals(5, CountedCopy.copies.size)
    }

    @Test
    fun aPageThatComesUnderACardIsCopiedOnceTheCardIsGone() = withMirror {
        Snapshot.withMutableSnapshot {
            covered = true
            pageKey = ReaderPage(1)
        }
        pass(1_500)
        assertEquals(1, CountedCopy.copies.size)
        Snapshot.withMutableSnapshot {
            covered = false
            stage.covered = { true }
        }
        pass(1_500)
        assertEquals("the stage has a card of its own", 1, CountedCopy.copies.size)
        Snapshot.withMutableSnapshot { stage.covered = { false } }
        copied(4)
    }

    @Test
    fun aCopyTakenWhileACardOpensIsNotShown() = withMirror {
        copied(3)
        CountedCopy.beforeDone = { stage.covered = { true } }
        Snapshot.withMutableSnapshot { pageKey = ReaderPage(1) }
        copied(4)
        pass(100)
        CountedCopy.beforeDone = {}
        assertTrue("thrown away", CountedCopy.copies.last().isRecycled)
        assertTrue("the one before stays", !CountedCopy.copies[2].isRecycled)
    }

    @Test
    fun theControlsAreNotInTheirOwnGlass() = withMirror { activity ->
        val (width, height) = activity.window.decorView.run { width.toFloat() to height.toFloat() }
        stage.rowAt = androidx.compose.ui.geometry.Rect(40f, height * 0.88f, width - 40f, height * 0.94f)
        CountedCopy.controls = { copy ->
            val scale = copy.width / width
            Canvas(copy).apply {
                drawColor(Color.GREEN)
                drawRect(40f * scale, height * 0.88f * scale, copy.width - 40f * scale, height * 0.94f * scale, Paint().apply { color = Color.RED })
            }
        }
        Snapshot.withMutableSnapshot { pageKey = ReaderPage(1) }
        copied(4)
        pass(100)
        val copy = CountedCopy.copies[3]
        val pixels = IntArray(copy.width * copy.height).also { copy.getPixels(it, 0, copy.width, 0, 0, copy.width, copy.height) }
        assertTrue(pixels.all { it == Color.GREEN })
    }

    @Test
    fun aClosingReaderIsNotCopiedAgain() = withMirror { activity ->
        activity.finish()
        pass(1_500)
        assertEquals(1, CountedCopy.copies.size)
    }
}

@Implements(PixelCopy::class)
class CountedCopy {
    companion object {
        val copies = mutableListOf<Bitmap>()
        val times = mutableListOf<Long>()

        /** Paints what the window shows. */
        var controls: ((Bitmap) -> Unit)? = null
        var beforeDone: () -> Unit = {}

        @JvmStatic
        @Implementation
        fun request(window: Window, src: Rect?, dest: Bitmap, callback: PixelCopy.OnPixelCopyFinishedListener, handler: Handler) {
            copies += dest
            times += System.nanoTime() / 1_000_000
            controls?.invoke(dest)
            handler.post {
                beforeDone()
                callback.onPixelCopyFinished(PixelCopy.SUCCESS)
            }
        }
    }
}
