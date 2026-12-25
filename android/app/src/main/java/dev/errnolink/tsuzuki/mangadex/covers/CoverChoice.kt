package dev.errnolink.tsuzuki.mangadex.covers

import exh.md.handlers.MangaDexArtwork
import kotlinx.serialization.Serializable

/** A numbered chapter and the volume it says it is in, if it says so. */
data class ChapterVolume(val number: Double, val volume: String?)

/**
 * Where a title's cover follows the reader to.
 *
 * @property url the cover it shows because of that, null while none did.
 * @property original the cover it had before.
 * @property number the chapter seen last.
 * @property goingOn whether that chapter was reached by reading on.
 */
@Serializable
data class CoverTrail(
    val url: String? = null,
    val original: String? = null,
    val number: Double? = null,
    val goingOn: Boolean = false,
)

/** Which cover belongs to a chapter. */
object CoverChoice {
    private val VolumeInName = Regex("""^\s*vol(?:ume)?\.?\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    fun volumeInName(name: String): String? = VolumeInName.find(name)?.groupValues?.get(1)

    /**
     * The volume of a chapter: its own, else that of the same chapter by another group or in another language, else
     * that of the nearest numbered chapter before it.
     */
    fun volume(own: String?, number: Double?, chapters: List<ChapterVolume>): String? {
        if (!own.isNullOrBlank()) return own
        if (number == null) return null
        return chapters.filter { it.number <= number && !it.volume.isNullOrBlank() }.maxByOrNull { it.number }?.volume
    }

    /**
     * The cover of [volume], else that of the last volume before it that has one. Null leaves the cover as it is.
     * [languages] are in order of preference; any other language comes after them.
     */
    fun cover(covers: List<MangaDexArtwork>, volume: String?, languages: List<String?>): MangaDexArtwork? {
        if (volume.isNullOrBlank()) return null
        val wanted = volume.toDoubleOrNull()
        val fitting = if (wanted == null) {
            covers.filter { it.volume.equals(volume, ignoreCase = true) }
        } else {
            val numbered = covers.mapNotNull { cover -> cover.volume?.toDoubleOrNull()?.let { it to cover } }.filter { it.first <= wanted }
            val last = numbered.maxOfOrNull { it.first }
            numbered.filter { it.first == last }.map { it.second }
        }
        return fitting.minByOrNull { cover -> languageRank(cover.locale, languages) }
    }

    /** 0 is best. "es" and "es-la" are close, but the exact one comes first. */
    fun languageRank(locale: String?, languages: List<String?>): Int {
        languages.forEachIndexed { index, language ->
            if (language == null || locale == null) return@forEachIndexed
            if (locale.equals(language, ignoreCase = true)) return index * 2
            if (locale.substringBefore('-').equals(language.substringBefore('-'), ignoreCase = true)) return index * 2 + 1
        }
        return languages.size * 2
    }

    /**
     * Whether the reader got as far as [number], which moves the cover, or only looks into a chapter again. With read
     * chapters after it, it counts once it follows the chapter seen last, since then the reader goes on from there.
     */
    fun goesOn(trail: CoverTrail, number: Double, numbers: Collection<Double>, laterRead: Boolean): Boolean = when {
        !laterRead -> true
        trail.number == number -> trail.goingOn
        trail.number == null -> false
        else -> numbers.filter { it < number }.maxOrNull() == trail.number
    }
}
