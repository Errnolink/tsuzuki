package dev.errnolink.tsuzuki.ui.details

/** Minimal chapter facts needed to decide whether Start reading must explain a gap. */
data class ContinueChapterFact(
    val number: Double,
    val read: Boolean,
    val readable: Boolean,
)

data class UnavailableStartPrompt(val unavailable: Double, val readable: Double)

internal fun unavailableStartPrompt(chapters: List<ContinueChapterFact>): UnavailableStartPrompt? {
    val first = chapters.filterNot { it.read }.minByOrNull { it.number } ?: return null
    if (first.readable) return null
    val next = chapters.asSequence()
        .filter { !it.read && it.number > first.number && it.readable }
        .minByOrNull { it.number }
        ?: return null
    return UnavailableStartPrompt(first.number, next.number)
}
