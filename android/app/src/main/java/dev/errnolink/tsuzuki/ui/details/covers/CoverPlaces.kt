package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/**
 * Where the lifted cover and what belongs to it stand, in px of the window. It is known before anything is measured,
 * so the cover can set off at once, and nothing in it depends on what is known about other covers, so nothing moves
 * when they arrive.
 *
 * @property slot the room of the lifted cover, 2 to 3. A cover stands whole on its lower edge.
 * @property small how large the cover is above the full page of covers, as a part of the lifted one.
 * @property strip the left and right edge of what slides sideways.
 * @property words the left and right edge of the name and the buttons.
 * @property beside whether these stand beside the cover, where the window is low.
 */
@Immutable
internal data class CoverPlaces(
    val slot: Rect,
    val small: Float,
    val smallTop: Float,
    val strip: ClosedFloatingPointRange<Float>,
    val words: ClosedFloatingPointRange<Float>,
    val beside: Boolean,
) {
    /** [up] is 0 for the lifted cover and 1 above the full page. */
    fun scale(up: Float) = lerp(1f, small, up)
    fun top(up: Float) = lerp(slot.top, smallTop, up)

    fun slotAt(up: Float): Rect {
        val width = slot.width * scale(up)
        return Rect(Offset(slot.center.x - width / 2f, top(up)), Size(width, slot.height * scale(up)))
    }
}

internal class Edges(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f)

internal fun Density.coverPlaces(width: Float, height: Float, edges: Edges, low: Boolean, rightToLeft: Boolean): CoverPlaces {
    val left = edges.left
    val right = width - edges.right
    val inner = right - left
    if (low) {
        val top = edges.top + 8.dp.toPx()
        // The next covers look out from below.
        val tall = (height - top - edges.bottom - 64.dp.toPx()).coerceAtLeast(96.dp.toPx())
        val part = inner * 0.54f
        // Out to the edge of the window on one side; towards the words the covers fade out.
        val strip = if (rightToLeft) right - part..width else 0f..left + part
        val margin = 20.dp.toPx()
        val words = if (rightToLeft) left + margin..right - part - margin else left + part + margin..right - margin
        val center = (strip.start + strip.endInclusive) / 2f
        return CoverPlaces(Rect(Offset(center - tall / 3f, top), Size(tall * 2f / 3f, tall)), 0.62f, top, strip, words, beside = true)
    }
    val top = edges.top + 36.dp.toPx()
    val tall = minOf(height * 0.5f, inner * 0.73f * 1.5f)
    val center = left + inner / 2f
    val words = minOf(inner - 32.dp.toPx(), 480.dp.toPx())
    return CoverPlaces(
        slot = Rect(Offset(center - tall / 3f, top), Size(tall * 2f / 3f, tall)),
        small = 0.585f,
        smallTop = edges.top + 16.dp.toPx(),
        strip = 0f..width,
        words = center - words / 2f..center + words / 2f,
        beside = false,
    )
}

/** The whole picture of this [ratio] as large as [slot] allows, on its lower edge. */
internal fun fitted(slot: Rect, ratio: Float): Rect {
    val width = minOf(slot.width, slot.height * ratio)
    val height = width / ratio
    return Rect(Offset(slot.center.x - width / 2f, slot.bottom - height), Size(width, height))
}
