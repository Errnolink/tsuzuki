package dev.errnolink.tsuzuki.ui.reader.viewer

import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.view.View
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** What two pages beside each other keep free for the fold, in pixels from the left edge of the reader's pages. */
@Immutable
internal data class PageFold(val left: Int, val right: Int)

/** Null wherever two pages stand in the middle of the window: no foldable, or one that lies flat. */
internal val LocalPageFold = compositionLocalOf<PageFold?> { null }

/** Android tells apps about folds since version 12L. */
@ChecksSdkIntAtLeast(parameter = 0, api = Build.VERSION_CODES.S_V2)
internal fun systemKnowsFolds(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.S_V2

/** The fold with a page on either side: upright, and half closed or a hinge between two screens. Flat glass has none. */
internal fun WindowLayoutInfo.separatingFold(): Rect? =
    displayFeatures.filterIsInstance<FoldingFeature>()
        .firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }
        ?.bounds

/** [left] and [right] of the fold among pages [width] wide. A fold near an edge does not divide them into two pages. */
internal fun pageFold(left: Int, right: Int, width: Int): PageFold? =
    PageFold(left, right).takeIf { width > 0 && minOf(left, width - right) >= width / 3 }

/** Where the pages of this reader start in the window and how wide they are. Movements of the window do not count. */
private fun View.pagesInWindow(): Pair<Int, Int> {
    var left = paddingLeft
    var view: View? = this
    while (view != null) {
        left += view.left
        view = view.parent as? View
    }
    return left to width - paddingLeft - paddingRight
}

/** The fold between two pages of the reader in [view], asked of the system only while [wanted]. */
@Composable
internal fun rememberPageFold(activity: Activity, view: View, wanted: Boolean): PageFold? {
    if (!wanted || !systemKnowsFolds()) return null
    val folds: Flow<Rect?> = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)
            .map { it.separatingFold() }
            .distinctUntilChanged()
    }
    val fold = folds.collectAsStateWithLifecycle(null).value ?: return null
    var pages by remember(view) { mutableStateOf(view.pagesInWindow()) }
    DisposableEffect(view) {
        val listener = View.OnLayoutChangeListener { laidOut, _, _, _, _, _, _, _, _ -> pages = laidOut.pagesInWindow() }
        view.addOnLayoutChangeListener(listener)
        pages = view.pagesInWindow()
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    val (left, width) = pages
    return pageFold(fold.left - left, fold.right - left, width)
}

/** Keeps the gap of a spread on the fold: [share] of the way through the spread stands at [centre]. */
@Immutable
internal data class FoldAlignment(private val share: Float, private val centre: Float) : Alignment {
    override fun align(size: IntSize, space: IntSize, layoutDirection: LayoutDirection): IntOffset {
        val room = space.width - size.width
        return IntOffset(
            x = (centre - size.width * share).roundToInt().coerceIn(minOf(0, room), maxOf(0, room)),
            y = ((space.height - size.height) / 2).coerceAtLeast(0),
        )
    }
}
