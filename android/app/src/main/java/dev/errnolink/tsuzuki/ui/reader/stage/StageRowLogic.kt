package dev.errnolink.tsuzuki.ui.reader.stage

/** A stretch of the row, in pixels from its left end. */
data class Span(val left: Float, val right: Float) {
    val width: Float get() = right - left
}

/** Where the three parts of the row stand. */
data class RowPlaces(val chapters: Span, val pill: Span, val settings: Span)

/**
 * The row at one moment. A button that is pressed, or whose card is open, takes [grow] more; the pill and the other
 * button give way. While the slider is held both buttons fold away and the pill has the whole [width].
 */
fun rowPlaces(
    width: Float,
    side: Float,
    gap: Float,
    grow: Float,
    give: Float,
    hasChapters: Boolean,
    chapters: Float,
    settings: Float,
    held: Float,
): RowPlaces {
    val here = (1f - held).coerceIn(0f, 1f)
    val first = if (hasChapters) ((side + grow * chapters - give * settings) * here).coerceAtLeast(0f) else 0f
    val last = ((side + grow * settings - (if (hasChapters) give * chapters else 0f)) * here).coerceAtLeast(0f)
    val air = gap * here
    return RowPlaces(
        chapters = Span(0f, first),
        pill = Span(if (hasChapters) first + air else 0f, width - last - air),
        settings = Span(width - last, width),
    )
}

/**
 * The place on the track, 0 at its left end and 1 at its right, for a finger that took hold at [start] of the place
 * [took] and is now [at] here. The track grows under the finger to [left]..[right]: that alone moves nothing, only the
 * finger's own way counts, and it always reaches both ends.
 */
fun heldPlace(took: Float, start: Float, at: Float, left: Float, right: Float): Float = when {
    at > start -> if (right <= start) 1f else took + (1f - took) * ((at - start) / (right - start)).coerceAtMost(1f)
    at < start -> if (left >= start) 0f else took - took * ((start - at) / (start - left)).coerceAtMost(1f)
    else -> took
}
