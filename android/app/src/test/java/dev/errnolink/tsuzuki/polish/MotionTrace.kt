package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/** Where something is in every frame of 16 ms while it moves. */
internal class MotionTrace(val values: List<Float>) {
    /** When it has gone [share] of its way for good, in milliseconds. */
    fun arrives(share: Float): Int {
        val first = values.first()
        val last = values.last()
        val far = abs(last - first) * (1f - share)
        return (values.indexOfLast { abs(it - last) > far } + 1) * 16
    }

    /** The longest way in one frame. */
    val step get() = values.zipWithNext { a, b -> abs(b - a) }.max()

    override fun toString() = values.joinToString(" ") { "%.2f".format(it) }
}

internal fun Window.trace(frames: Int, value: Window.() -> Float) = MotionTrace(listOf(value()) + List(frames) { frame(); value() })

/** The place of these words in the window, also where they are outside of it. */
internal fun Window.placeOf(text: String): Offset =
    nodes().last { node -> node.layoutInfo.isAttached && node.label().any { it == text } }.layoutInfo.coordinates.localToWindow(Offset.Zero)

/** How well these words of the header can be read, 0 where they are not there. */
internal fun Window.headerWords(text: String): Float =
    words { it == text }.filter { it.bottom < 130 * density }.maxOfOrNull { it.alpha } ?: 0f
