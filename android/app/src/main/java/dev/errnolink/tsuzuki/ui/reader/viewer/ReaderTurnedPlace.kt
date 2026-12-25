package dev.errnolink.tsuzuki.ui.reader.viewer

import androidx.compose.animation.core.snap
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.IntSize
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import me.saket.telephoto.zoomable.ZoomableState

/*
 * Turning or unfolding the device makes the reader again in another size. What the viewers keep for
 * that is measured in the page, not in pixels of the old window. Both are read only at the moment
 * of saving, so nothing is tracked while the reader scrolls or zooms.
 */

/** How far a page is zoomed in, and which point of it stands in the middle. */
internal class KeptZoom(
    private var viewport: IntSize = IntSize.Zero,
    private var zoom: Float = 1f,
    private var middle: Offset = Offset(0.5f, 0.5f),
) {
    private var read: () -> KeptZoom? = { null }

    /** The zoom factor of a zoom the reader made itself, which it makes again for the new size. */
    var automatic = 0f

    /** What to come back to in a viewport of [size], or null when nothing was zoomed elsewhere. */
    fun toRestoreIn(size: IntSize): KeptZoom? = takeIf { zoom > 1.01f && viewport != size && viewport != IntSize.Zero }

    fun follow(state: ZoomableState, size: IntSize) {
        read = { read(state, size) }
    }

    fun capture() {
        val now = read() ?: return
        viewport = now.viewport
        zoom = now.zoom
        middle = now.middle
    }

    private fun read(state: ZoomableState, size: IntSize): KeptZoom? {
        val transformation = state.contentTransformation
        @Suppress("DEPRECATION")
        val bounds = state.transformedContentBounds
        if (!transformation.isSpecified || bounds.isEmpty) return null
        val zoom = transformation.scaleMetadata.userZoom
        val own = abs(zoom * transformation.scaleMetadata.initialScale.scaleX - automatic) > 0.01f
        return KeptZoom(
            viewport = size,
            zoom = if (own) zoom else 1f,
            middle = Offset((size.width / 2f - bounds.left) / bounds.width, (size.height / 2f - bounds.top) / bounds.height),
        )
    }

    suspend fun applyTo(state: ZoomableState, size: IntSize) {
        val centre = Offset(size.width / 2f, size.height / 2f)
        // A zoom factor counts from the pixels of the page, and what is kept from the fitted page.
        val fitted = state.contentTransformation.scaleMetadata.initialScale.scaleX
        state.zoomTo(zoomFactor = zoom * fitted, centroid = centre, animationSpec = snap())
        @Suppress("DEPRECATION")
        val bounds = state.transformedContentBounds
        val now = Offset(bounds.left + bounds.width * middle.x, bounds.top + bounds.height * middle.y)
        if ((centre - now).isSpecified) state.panBy(centre - now, snap())
    }

    companion object {
        val Saver = Saver<KeptZoom, FloatArray>(
            save = {
                it.capture()
                floatArrayOf(it.viewport.width.toFloat(), it.viewport.height.toFloat(), it.zoom, it.middle.x, it.middle.y)
            },
            restore = { KeptZoom(IntSize(it[0].toInt(), it[1].toInt()), it[2], Offset(it[3], it[4])) },
        )
    }
}

/**
 * Brings the zoom of a page over to a window of another size, once [ready] says that the page is
 * there. [onRestore] is called before that, so that no automatic zoom comes on top.
 */
@Composable
internal fun rememberKeptZoom(
    state: ZoomableState,
    size: IntSize,
    ready: Boolean,
    allowed: Boolean,
    onRestore: () -> Unit,
): KeptZoom {
    val kept = rememberSaveable(saver = KeptZoom.Saver) { KeptZoom() }
    val restore = remember(state) { if (allowed) kept.toRestoreIn(size) else null }
    DisposableEffect(state) {
        if (restore == null) kept.follow(state, size) else onRestore()
        onDispose { kept.capture() }
    }
    if (restore != null) {
        LaunchedEffect(state, ready) {
            if (!ready) return@LaunchedEffect
            @Suppress("DEPRECATION")
            snapshotFlow { state.transformedContentBounds }.first { !it.isEmpty }
            restore.applyTo(state, size)
            kept.follow(state, size)
        }
    }
    return kept
}

/** The place of a strip: a page of a chapter, and how much of that page is above the window. */
internal class KeptStripPlace(var chapterId: Long = -1L, var pageIndex: Int = -1, var fraction: Float = 0f) {
    var read: () -> KeptStripPlace? = { null }

    fun targetIn(items: List<ReaderUiItem>): WebtoonSnapTarget? =
        if (pageIndex < 0) null else resolveWebtoonSnapTarget(items, chapterId, pageIndex, fraction)

    companion object {
        val Saver = Saver<KeptStripPlace, List<Any>>(
            save = { kept -> (kept.read() ?: kept).run { listOf(chapterId, pageIndex, fraction) } },
            restore = { KeptStripPlace(it[0] as Long, it[1] as Int, it[2] as Float) },
        )
    }
}

/**
 * Where a strip stands or is on its way to. A share of a page can only be found once the height of that page is known,
 * and a page nobody opened yet has none before its picture is decoded. Until then [wanted] is kept: after a turn, after
 * Android ended the app, and after a jump. The first move of the reader ends it.
 */
internal class StripStart(val list: LazyListState, wanted: KeptStripPlace?) {
    var wanted by mutableStateOf(wanted)
    private var width = 0
    private var gap: (Int) -> Int = { 0 }

    fun measured(width: Int, gap: (Int) -> Int) {
        this.width = width
        this.gap = gap
    }

    /** Goes as far to [wanted] as the pages in [items] allow. Returns the item it moved to and the offset in it. */
    fun settle(items: List<ReaderUiItem>): Pair<Int, Int>? {
        val place = wanted ?: return null
        val target = place.targetIn(items)
        if (target == null) {
            wanted = null
            return null
        }
        val ratio = items[target.itemIndex].ratio()
        val offset =
            if (ratio > 0f && width > 0) {
                val inside = (target.chunkFraction * (width / ratio + gap(target.itemIndex))).roundToInt()
                // The picture is there but the list has not given the page its height yet. Going now would pass its end.
                val laid = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target.itemIndex }
                if (laid != null && laid.size <= inside) return null
                wanted = null
                inside
            } else {
                // The right page or slice at least. Its height is not known.
                if (list.firstVisibleItemIndex == target.itemIndex) return null
                0
            }
        list.requestScrollToItem(target.itemIndex, offset)
        return target.itemIndex to offset
    }
}

internal fun ReaderUiItem.ratio(): Float =
    when (this) {
        is ReaderUiItem.Page -> page.aspectRatio
        is ReaderUiItem.SplitPage -> split.aspectRatio
        else -> 0f
    }

@Composable
internal fun rememberStripStart(items: List<ReaderUiItem>, initialIndex: Int): StripStart {
    val kept = rememberSaveable(saver = KeptStripPlace.Saver) { KeptStripPlace() }
    val start = remember {
        val turned = kept.targetIn(items)
        val place = turned?.let { KeptStripPlace(kept.chapterId, kept.pageIndex, kept.fraction) }
        StripStart(LazyListState(turned?.itemIndex ?: initialIndex), place)
    }
    val current by rememberUpdatedState(items)
    SideEffect {
        // A place that is still being looked for is the one to keep.
        kept.read = { start.wanted ?: start.list.placeIn(current) }
    }
    return start
}

private fun LazyListState.placeIn(items: List<ReaderUiItem>): KeptStripPlace? {
    // Not simply the first one: on a stage the list also holds what lies above the screen.
    val first = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex } ?: return null
    val chapterId = items.getOrNull(first.index)?.chapterId ?: return null
    return resolveWebtoonSubPageState(items, first.index, first.offset, first.size)
        ?.let { KeptStripPlace(chapterId, it.pageIndex, it.inPageFraction) }
}
