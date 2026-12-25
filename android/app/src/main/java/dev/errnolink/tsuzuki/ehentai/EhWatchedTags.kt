package dev.errnolink.tsuzuki.ehentai

import org.jsoup.nodes.Document

/** The reader's own tags from the site's "My Tags" page, as `namespace:name`. */
data class EhMyTags(val watched: List<String>, val hidden: List<String>) {
    companion object {
        fun parse(page: Document): EhMyTags {
            val rows = page.select("#usertags_outer > [id^=usertag_]").mapNotNull { row ->
                val tag = row.selectFirst(".gt, .gtl, .gtw")?.attr("title")?.trim()?.takeIf { ':' in it } ?: return@mapNotNull null
                tag to row
            }
            fun marked(kind: String) = rows.filter { (_, row) -> row.selectFirst("input[id^=$kind][checked]") != null }.map { it.first }
            val hidden = marked("taghide_")
            return EhMyTags(marked("tagwatch_") - hidden.toSet(), hidden)
        }
    }
}

/**
 * Searches for watched tags in groups, because the site takes eight terms per search.
 *
 * The groups take turns, one request per page of results, so that every watched tag shows up early without more load.
 */
class EhWatchedSearch(tags: EhMyTags, query: String) {
    private val room = TERMS - terms(query)
    private val left = tags.hidden.take((room / 2).coerceAtLeast(0))
    private val hidden = tags.hidden.toSet()

    /** What is added to the reader's own words, one per group. */
    val queries: List<String> = (room - left.size).takeIf { it > 0 && tags.watched.isNotEmpty() }?.let { size ->
        tags.watched.chunked(size) { group ->
            val any = if (group.size > 1) "~" else ""
            (group.map { any + term(it) } + left.map { "-" + term(it) }).joinToString(" ")
        }
    }.orEmpty()

    /** Hidden tags that found no room in the search are taken out of its results. */
    fun shows(tags: List<String>) = tags.none { it in hidden }

    /** Which group is asked next, from where, and which groups still have something. */
    data class Turn(val group: Int, val from: Long?, val waiting: List<Pair<Int, Long?>>) {
        /** @param next where this group goes on, or null at its end. */
        fun after(next: Long?): Turn? {
            val queue = if (next == null) waiting else waiting + (group to next)
            return queue.firstOrNull()?.let { Turn(it.first, it.second, queue.drop(1)) }
        }
    }

    fun firstTurn(): Turn? = queries.indices.map { it to null as Long? }.let { all ->
        all.firstOrNull()?.let { Turn(it.first, null, all.drop(1)) }
    }

    private fun term(tag: String): String {
        val (space, name) = tag.split(":", limit = 2)
        return if (' ' in name) "$space:\"$name$\"" else "$space:$name$"
    }

    private companion object {
        const val TERMS = 8
        fun terms(query: String) = Regex("(?:[^\\s\"]|\"[^\"]*\"?)+").findAll(query).count()
    }
}
