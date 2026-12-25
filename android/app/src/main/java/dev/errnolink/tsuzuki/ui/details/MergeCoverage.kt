package dev.errnolink.tsuzuki.ui.details

import eu.kanade.tachiyomi.source.model.SChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.chapter.service.isUnavailableRelease
import tachiyomi.domain.chapter.service.unavailable

/** Numbered releases only: missing sequence numbers aren't evidence of a missing chapter. */
internal class MergeCoverage private constructor(
    val available: Set<Double>,
    val missing: Set<Double>,
    private val unique: Map<Long, Set<Double>>,
    private val byTitle: Map<Long, Set<Double>>,
) {
    fun exclusive(id: Long?) = unique[id].orEmpty()
    fun numbers(id: Long?) = byTitle[id].orEmpty()

    companion object {
        fun from(chapters: List<Chapter>): MergeCoverage {
            val byTitle = mutableMapOf<Long, MutableSet<Double>>()
            val missing = mutableSetOf<Double>()
            val available = mutableSetOf<Double>()
            val repeated = mutableSetOf<Double>()
            for (chapter in chapters) {
                if (!chapter.isRecognizedNumber || !chapter.chapterNumber.isFinite()) continue
                val number = chapter.chapterNumber
                if (chapter.unavailable) {
                    missing.add(number)
                } else if (byTitle.getOrPut(chapter.originId ?: chapter.mangaId) { mutableSetOf() }.add(number) && !available.add(number)) {
                    repeated.add(number)
                }
            }
            missing.removeAll(available)
            val unique = if (repeated.isEmpty()) byTitle else byTitle.mapValues { (_, numbers) -> numbers - repeated }
            return MergeCoverage(available, missing, unique, byTitle)
        }
    }
}

internal fun readableNumbers(title: String, chapters: List<SChapter>): Set<Double> = buildSet {
    for (chapter in chapters) {
        if (isUnavailableRelease(chapter.name, chapter.memo)) continue
        val number = ChapterRecognition.parseChapterNumber(title, chapter.name, chapter.chapter_number.toDouble())
        if (number >= 0 && number.isFinite()) add(number)
    }
}

private fun Double.label() = toString().removeSuffix(".0")

internal fun Set<Double>.chapterSpan(): String {
    if (isEmpty()) return ""
    val first = min().label()
    return if (size == 1) first else "$first–${max().label()}"
}

/** Unlike a span, this describes exactly which chapter numbers change. */
internal fun Set<Double>.releaseList(): String {
    val ordered = sorted()
    val parts = mutableListOf<String>()
    var i = 0
    while (i < ordered.size) {
        if (parts.size == 3) {
            parts.add("+${ordered.size - i}")
            break
        }
        val first = ordered[i++]
        var last = first
        while (i < ordered.size && last % 1 == 0.0 && ordered[i] == last + 1) last = ordered[i++]
        parts.add(if (first == last) first.label() else "${first.label()}–${last.label()}")
    }
    return parts.joinToString(", ")
}
