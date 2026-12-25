package dev.errnolink.tsuzuki.ehentai

import org.jsoup.nodes.Document

/** What the site's own overview says about how many images may still be loaded. */
sealed interface EhImageLimits {
    data class Count(val used: Int, val limit: Int, val perMinute: Int?, val resetCost: Int?) : EhImageLimits

    /** No numbers, for example for a restricted address. The site's own words. */
    data class Words(val text: String) : EhImageLimits

    companion object {
        const val URL = "https://e-hentai.org/home.php"
        private val USED = Regex("currently at ([\\d,]+) towards .{0,40}?limit of ([\\d,]+)", RegexOption.IGNORE_CASE)
        private val RATE = Regex("rate of ([\\d,]+) per minute", RegexOption.IGNORE_CASE)
        private val COST = Regex("([\\d,]+) GP", RegexOption.IGNORE_CASE)

        /** Null when the page is not the overview, as for a reader who is not logged in. */
        fun parse(page: Document): EhImageLimits? {
            val box = page.select("h2").firstOrNull { it.text().contains("Image Limit", ignoreCase = true) }?.nextElementSibling()
                ?: page.select(".homebox").firstOrNull { USED.containsMatchIn(it.text()) }
            val text = box?.text()?.ifBlank { null } ?: return null
            val (used, limit) = USED.find(text)?.destructured ?: return Words(text.take(400))
            return Count(
                used = used.number() ?: return Words(text.take(400)),
                limit = limit.number() ?: return Words(text.take(400)),
                perMinute = RATE.find(text)?.groupValues?.get(1)?.number(),
                resetCost = COST.find(text)?.groupValues?.get(1)?.number(),
            )
        }

        private fun String.number() = replace(",", "").toIntOrNull()
    }
}
