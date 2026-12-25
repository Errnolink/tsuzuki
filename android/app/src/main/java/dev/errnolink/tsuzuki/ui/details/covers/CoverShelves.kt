package dev.errnolink.tsuzuki.ui.details.covers

import exh.md.utils.MdCoverVariantUtil

/** The covers of one language, by volume. */
internal data class CoverShelf(val language: String?, val covers: List<TitleCover>)

internal object CoverShelves {
    /** The languages shown without asking: that of the chapters and the original. All, if there is neither. */
    fun languages(covers: List<TitleCover>, mine: String?, original: String?, current: TitleCover? = null): List<String?> {
        val known = covers.groupingBy { it.language }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val first = wanted(known.filterNotNull(), mine, original)
        // The cover the title has now is always there to be seen.
        val shown = if (current == null) first else first + current.language
        return if (first.isEmpty()) known else shown.distinct()
    }

    /** Which of the [known] languages are that of the chapters and the original. */
    fun wanted(known: List<String>, mine: String?, original: String?): List<String> = listOfNotNull(mine, original).mapNotNull { wanted ->
        known.firstOrNull { it.equals(wanted, ignoreCase = true) }
            ?: known.firstOrNull { it.substringBefore('-').equals(wanted.substringBefore('-'), ignoreCase = true) }
    }

    /** The languages behind the filter. */
    fun others(covers: List<TitleCover>, shown: List<String?>): List<String> =
        covers.mapNotNull { it.language }.distinct().filter { it !in shown }.sorted()

    fun shelves(covers: List<TitleCover>, languages: List<String?>): List<CoverShelf> = languages.distinct().mapNotNull { language ->
        covers.filter { it.language == language }
            .sortedWith(compareBy<TitleCover> { it.kind }.thenBy(nullsLast()) { it.number })
            .takeIf { it.isNotEmpty() }
            ?.let { CoverShelf(language, it) }
    }

    /** The cover a title has now: the one [chosen] in the gallery, else the one its address points to. */
    fun current(covers: List<TitleCover>, thumbnailUrl: String?, custom: Boolean, chosen: String?): TitleCover? {
        val url = (if (custom) chosen else thumbnailUrl) ?: return null
        val wanted = MdCoverVariantUtil.normalizeCoverUrl(url)
        return covers.firstOrNull { MdCoverVariantUtil.normalizeCoverUrl(it.url) == wanted }
    }
}
