package dev.errnolink.tsuzuki.ui.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import dev.errnolink.tsuzuki.designsystem.M3Motion
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Moves the covers to a picked category on the clock of its name. A category further away than the
 * next one slides in just the same: the pager goes to the page before it at once, and a picture of
 * the covers that were on screen stands over that page until they have left.
 */
@Stable
internal class CoverSlide(
    private val pager: PagerState,
    private val picture: GraphicsLayer,
    private val scope: CoroutineScope,
) {
    /** The picture of [from] stands over [page], and the target is on this [side] of it. */
    private class Cover(val from: Int, val page: Int, val side: Int)

    private var cover by mutableStateOf<Cover?>(null)
    private var wanted by mutableStateOf(false)
    private var taken = false
    private val shown = Animatable(1f)

    suspend fun slideTo(page: Int, reduced: Boolean) {
        if (pager.pageCount == 0) return
        val target = page.coerceIn(0, pager.pageCount - 1)
        if (reduced) {
            pager.scrollToPage(target)
            return
        }
        val steps = target - pager.currentPage
        try {
            if (abs(steps) > 1) {
                val side = steps.sign
                // Covers that are already moving have no picture that would fit the new place.
                if (cover == null && pager.currentPageOffsetFraction == 0f) {
                    if (!taken) {
                        wanted = true
                        // It is drawn at the end of the next frame.
                        withFrameNanos {}
                        withFrameNanos {}
                    }
                    if (taken) {
                        shown.snapTo(1f)
                        cover = Cover(pager.currentPage, target - side, side)
                    }
                }
                pager.scrollToPage(target - side)
            }
            pager.animateScrollToPage(target, animationSpec = tween(M3Motion.Medium3, easing = M3Motion.InOut))
            drop()
        } finally {
            wanted = false
            // Cut short: the covers of the page itself come through.
            if (cover != null) {
                scope.launch {
                    shown.animateTo(0f, tween(M3Motion.Short3, easing = M3Motion.Standard))
                    drop()
                }
            }
        }
    }

    /** The page whose covers are to be seen where the pager is at [page]. */
    fun onScreen(page: Int): Int = cover?.takeIf { it.page == page }?.from ?: page

    /** Less than half of the way to another page is done. */
    val leaving: Boolean get() = pager.currentPage == (cover?.page ?: pager.settledPage)

    /** The page that shares the screen with [onScreen] of the current one, or -1. */
    fun beside(): Int {
        val side = pager.currentPageOffsetFraction.sign.toInt()
        val current = pager.currentPage
        val over = cover
        return when {
            side == 0 -> -1
            over != null && current == over.page + over.side -> over.from
            else -> current + side
        }
    }

    private fun drop() {
        cover = null
        taken = false
    }

    /**
     * Drawn by the page and not by the pager: what a page leaves behind in the picture stays as it was
     * once the page is gone, while the pager's own layer would go on to show the next one.
     */
    internal fun ContentDrawScope.drawPage(page: Int, ready: Boolean) {
        if (page != pager.currentPage || cover != null) {
            drawContent()
        } else if (ready || wanted) {
            picture.alpha = 1f
            picture.record { this@drawPage.drawContent() }
            taken = true
            drawLayer(picture)
        } else {
            taken = false
            drawContent()
        }
    }

    internal fun ContentDrawScope.drawPages() {
        val over = cover
        if (over == null) {
            drawContent()
            return
        }
        val direction = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
        val x = (over.page - pager.currentPage - pager.currentPageOffsetFraction) * size.width * direction
        if (x * over.side * direction > 1f) {
            // The pager has not jumped yet.
            drawLayer(picture)
            return
        }
        val alpha = shown.value
        if (alpha < 1f) {
            drawContent()
        } else {
            val target = x + over.side * direction * size.width
            clipRect(left = target, right = target + size.width) { this@drawPages.drawContent() }
        }
        picture.alpha = alpha
        translate(left = x) { drawLayer(picture) }
    }
}

@Composable
internal fun rememberCoverSlide(pager: PagerState): CoverSlide {
    val picture = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    return remember(pager, picture) { CoverSlide(pager, picture, scope) }
}

/** On the pager itself. */
internal fun Modifier.coverSlide(slide: CoverSlide): Modifier = drawWithContent { with(slide) { drawPages() } }

/** On each of its pages. The picture is kept up to date while [ready], when a pick can come at any moment. */
internal fun Modifier.coverPage(slide: CoverSlide, page: Int, ready: () -> Boolean): Modifier =
    drawWithContent { with(slide) { drawPage(page, ready()) } }
