package dev.errnolink.tsuzuki.ui.reader

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

internal fun mirrorSnapshotSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width <= 0 || height <= 0) return null
    val divisor = maxOf(4f, maxOf(width, height) / 1024f)
    return (width / divisor).roundToInt().coerceAtLeast(1) to (height / divisor).roundToInt().coerceAtLeast(1)
}

internal class ReaderMirrorSnapshotState<T> {
    var displayed by mutableStateOf<T?>(null)
        private set
    private var copying = false
    private var pending = false
    private var disposed = false

    fun request(): Boolean {
        if (disposed) return false
        pending = copying
        copying = true
        return !pending
    }

    fun complete(candidate: T?, success: Boolean, release: (T) -> Unit): Boolean {
        copying = false
        if (candidate != null) {
            if (disposed || pending || !success) release(candidate) else displayed = candidate
        }
        return !disposed && pending
    }

    fun dispose() {
        disposed = true
        displayed = null
    }
}

private fun snapshot(window: Window, page: View): Pair<Rect, Bitmap>? {
    if (!page.isAttachedToWindow) return null
    val loc = IntArray(2)
    page.getLocationInWindow(loc)
    val rect = Rect(loc[0], loc[1], loc[0] + page.width, loc[1] + page.height)
    val decor = window.decorView
    if (!rect.intersect(0, 0, decor.width, decor.height)) return null
    val (width, height) = mirrorSnapshotSize(rect.width(), rect.height()) ?: return null
    return try {
        rect to Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    } catch (_: OutOfMemoryError) {
        null
    }
}

/** Takes the controls out of this copy of the page before anyone sees it. */
private fun Bitmap.takeOut(covers: PageCovers, room: CopiedPage): Boolean {
    room.resize(width, height)
    getPixels(room.pixels, 0, width, 0, 0, width, height)
    if (!covers.takeOut(room)) return false
    setPixels(room.pixels, 0, width, 0, 0, width, height)
    return true
}

/** What closes over the page may still fade for this long once it is closed. */
private const val FadeOutMillis = 200L

/**
 * The page as the glass of the controls sees it: a small copy of the window, in which the page beside each control
 * takes its place, since the controls lie in the same window. Whatever else opens over the page never gets into it.
 */
@Composable
internal fun ReaderPageMirror(
    window: Window,
    page: View,
    glass: GlassContext,
    active: Boolean,
    pageKey: ReaderPage?,
    ready: Boolean,
    stage: ReaderStageState?,
    /** A menu or a dialog is open. The stage knows of its own cards by itself. */
    covered: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!active || !glass.enabled) return
    val density = LocalDensity.current
    val controls by rememberUpdatedState(stage)
    val under by rememberUpdatedState(covered)
    val room = remember { CopiedPage() }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val state = remember(page, window) { ReaderMirrorSnapshotState<Bitmap>() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(state) { onDispose { state.dispose() } }

    fun clear() = !under && controls?.covered?.invoke() != true

    fun capture() {
        if ((window.context as? Activity)?.isFinishing == true || !state.request()) return
        val (rect, bitmap) = snapshot(window, page) ?: run {
            state.complete(null, false, Bitmap::recycle)
            return
        }
        val covers = controls?.covers(rect.toComposeRect(), bitmap.width, bitmap.height, density)
        fun finish(success: Boolean) {
            val clean = success && clear() && (covers == null || bitmap.takeOut(covers, room))
            if (state.complete(bitmap, clean, Bitmap::recycle)) capture()
        }
        try {
            PixelCopy.request(window, rect, bitmap, { finish(it == PixelCopy.SUCCESS) }, handler)
        } catch (_: IllegalArgumentException) {
            finish(false)
        } catch (_: IllegalStateException) {
            finish(false)
        }
    }

    suspend fun captureClear() {
        if (!clear()) {
            snapshotFlow { clear() }.first { it }
            delay(FadeOutMillis)
        }
        capture()
    }

    LaunchedEffect(state, pageKey, ready, viewport) {
        if (viewport == IntSize.Zero) return@LaunchedEffect
        withFrameNanos { }
        captureClear()
        // The first copy may show a page still being drawn or turned. A new page or closed controls end the wait.
        delay(350L)
        captureClear()
        delay(850L)
        captureClear()
    }
    val picture = remember(state.displayed) { state.displayed?.asImageBitmap() }
    val sized = modifier.onSizeChanged { viewport = it }
    Box(
        if (picture == null) sized else sized.graphicsLayer { alpha = 0f }.glassSource(glass).drawBehind {
            drawImage(image = picture, dstSize = size.toIntSize())
        },
    )
}
