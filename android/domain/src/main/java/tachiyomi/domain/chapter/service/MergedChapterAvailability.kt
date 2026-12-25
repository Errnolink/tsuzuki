package tachiyomi.domain.chapter.service

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.MergedMangaReference

val Chapter.unavailable: Boolean
    get() = isUnavailableRelease(name, memo)

fun isUnavailableRelease(name: String, memo: JsonObject): Boolean =
    name.endsWith(" · Unavailable") || (memo["nekoUnavailable"] as? JsonPrimitive)?.booleanOrNull == true

/** Replace a placeholder only if the user's filtered sources actually contain that release. */
internal fun preferAvailableChapters(
    preferred: List<Chapter>,
    candidates: List<Chapter>,
    references: List<MergedMangaReference>,
): List<Chapter> {
    if (preferred.none { it.isRecognizedNumber && it.unavailable }) return preferred
    val missing = preferred.filter { it.isRecognizedNumber && it.unavailable }.mapTo(hashSetOf()) { it.chapterNumber }
    val replacements = mutableMapOf<Double, Chapter>()
    val priorities = references.associate { it.mangaId to it.chapterPriority }
    for (chapter in candidates) {
        val number = chapter.chapterNumber
        if (number !in missing || chapter.unavailable) continue
        val current = replacements[number]
        if (current == null || (priorities[chapter.mangaId] ?: Int.MAX_VALUE) < (priorities[current.mangaId] ?: Int.MAX_VALUE)) {
            replacements[number] = chapter
        }
    }
    if (replacements.isEmpty()) return preferred
    val present = preferred.filter { it.chapterNumber in replacements && !it.unavailable }.mapTo(hashSetOf()) { it.chapterNumber }
    return preferred.mapNotNull { chapter ->
        val replacement = replacements[chapter.chapterNumber]
        when {
            replacement == null || !chapter.unavailable -> chapter
            present.add(chapter.chapterNumber) -> replacement.copy(sourceOrder = chapter.sourceOrder)
            else -> null
        }
    }
}

/** Origin-keyed equivalent of [preferAvailableChapters] for converted merged titles. */
internal fun preferAvailableOriginChapters(
    preferred: List<Chapter>,
    candidates: List<Chapter>,
    origins: List<MergeOrigin>,
): List<Chapter> {
    if (preferred.none { it.isRecognizedNumber && it.unavailable }) return preferred
    val missing = preferred.filter { it.isRecognizedNumber && it.unavailable }.mapTo(hashSetOf()) { it.chapterNumber }
    val replacements = mutableMapOf<Double, Chapter>()
    val priorities = origins.associate { it.id to it.priority }
    for (chapter in candidates) {
        val number = chapter.chapterNumber
        if (number !in missing || chapter.unavailable) continue
        val current = replacements[number]
        val chapterPriority = chapter.originId?.let { priorities[it] } ?: Int.MAX_VALUE
        val currentPriority = current?.originId?.let { priorities[it] } ?: Int.MAX_VALUE
        if (current == null || chapterPriority < currentPriority) {
            replacements[number] = chapter
        }
    }
    if (replacements.isEmpty()) return preferred
    val present = preferred.filter { it.chapterNumber in replacements && !it.unavailable }.mapTo(hashSetOf()) { it.chapterNumber }
    return preferred.mapNotNull { chapter ->
        val replacement = replacements[chapter.chapterNumber]
        when {
            replacement == null || !chapter.unavailable -> chapter
            present.add(chapter.chapterNumber) -> replacement.copy(sourceOrder = chapter.sourceOrder)
            else -> null
        }
    }
}

/** A saved reader ID or an Updates link can refer to a release hidden by source priority. */
fun resolveMergedChapter(id: Long, visible: List<Chapter>, all: List<Chapter>): Chapter? {
    visible.firstOrNull { it.id == id }?.let { return it }
    val requested = all.firstOrNull { it.id == id && it.isRecognizedNumber } ?: return null
    return visible.firstOrNull { it.chapterNumber == requested.chapterNumber && !it.unavailable }
}
