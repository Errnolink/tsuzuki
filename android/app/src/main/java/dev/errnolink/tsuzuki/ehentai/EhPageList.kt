package dev.errnolink.tsuzuki.ehentai

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException

/**
 * The pages of a gallery from its first thumbnail page alone.
 *
 * The address of a page holds a part of the image's checksum, so it cannot be made up. Pages past the first thumbnails
 * therefore get a stand-in, the thumbnail page they are on with `#page=<number>`, and [viewerUrl] looks the address up
 * when the page is wanted. Every thumbnail page is fetched at most once: what it held is kept in memory and on disk.
 */
class EhPageList(private val now: () -> Long = System::currentTimeMillis, private val folder: () -> File?) {
    private val known = object : LinkedHashMap<String, MutableMap<Int, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<Int, String>>) = size > GALLERIES
    }
    private val lock = Mutex()

    private class Opened(val at: Long, val pages: List<String>)

    /** Galleries whose first page just passed by, for their details or previews. */
    private val opened = object : LinkedHashMap<String, Opened>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Opened>) = size > GALLERIES
    }

    /** Remembers what a page of a gallery shows, so that opening the reader does not ask for it again. */
    suspend fun seen(page: Document, links: List<String>) {
        val gallery = page.location().toHttpUrlOrNull() ?: return
        val id = id(gallery) ?: return
        val pages = fromFirstPage(gallery, page, links)
        if (pages != null) {
            synchronized(opened) { opened[id] = Opened(now(), pages) }
        } else if (links.isNotEmpty()) {
            lock.withLock { remember(id, links) }
        }
    }

    /** The pages of a gallery that was looked at a moment ago. */
    fun justSeen(gallery: HttpUrl): List<String>? = synchronized(opened) { opened[id(gallery)] }
        ?.takeIf { now() - it.at in 0..MOMENT }?.pages

    /** Null when the page does not say plainly what it shows, so that the thumbnails are walked instead. */
    suspend fun fromFirstPage(gallery: HttpUrl, page: Document, links: List<String>): List<String>? {
        val shown = shown(page) ?: return null
        val matches = links.withIndex().all { (index, link) -> number(link) == index + 1 }
        if (links.isEmpty() || shown.first != 1 || shown.last != links.size || shown.total < links.size || !matches) return null
        val id = id(gallery) ?: return null

        if (shown.total > links.size) lock.withLock { remember(id, links) }
        return links + (links.size + 1..shown.total).map { standIn(gallery, (it - 1) / links.size, it) }
    }

    fun isStandIn(url: String) = url.toHttpUrlOrNull()?.let { it.fragment?.startsWith(MARK) == true && id(it) != null } == true

    /**
     * The address behind a stand-in.
     *
     * @param fetch loads a thumbnail page.
     * @param links reads the page addresses on it.
     */
    suspend fun viewerUrl(standIn: String, fetch: suspend (String) -> Document, links: (Document) -> List<String>): String {
        val url = standIn.toHttpUrl()
        val id = id(url)!!
        val wanted = url.fragment!!.removePrefix(MARK).toInt()
        // One at a time: the pages of a chapter are wanted together and mostly share a thumbnail page
        return lock.withLock {
            stored(id)[wanted]?.let { return@withLock it }

            suspend fun look(thumbnails: Int): Shown? {
                val page = fetch(standIn(url, thumbnails, wanted).substringBefore('#'))
                remember(id, links(page))
                return shown(page)
            }

            val asked = url.queryParameter("p")?.toInt() ?: 0
            var shown = look(asked)
            if (wanted !in stored(id)) {
                // The account now shows another number of thumbnails per page. The last page does not tell how many.
                if (shown != null && shown.last >= shown.total && asked != 0) shown = look(0)
                val size = shown?.let { it.last - it.first + 1 } ?: 0
                if (size > 0 && wanted !in stored(id) && (wanted - 1) / size != asked) look((wanted - 1) / size)
            }
            stored(id)[wanted] ?: throw IOException("Page $wanted is not in the gallery any more")
        }
    }

    private fun stored(id: String) = known.getOrPut(id) {
        val lines = file(id)?.takeIf { it.isFile }?.let { runCatching { it.readLines() }.getOrNull() }.orEmpty()
        lines.mapNotNull { line -> number(line)?.let { it to line } }.toMap(mutableMapOf())
    }

    private fun remember(id: String, links: List<String>) {
        val pages = stored(id)
        val new = links.filter { link -> number(link)?.let { pages[it] != link } == true }
        new.forEach { pages[number(it)!!] = it }
        if (new.isEmpty()) return
        runCatching {
            val file = file(id) ?: return
            file.parentFile!!.mkdirs()
            file.appendText(new.joinToString("") { "$it\n" })
            file.parentFile!!.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(FILES).forEach { it.delete() }
        }
    }

    private fun file(id: String) = runCatching { folder() }.getOrNull()?.let { File(it, id) }

    private fun standIn(gallery: HttpUrl, thumbnails: Int, number: Int) = gallery.newBuilder()
        .setQueryParameter("p", thumbnails.toString())
        .fragment("$MARK$number")
        .build().toString()

    internal class Shown(val first: Int, val last: Int, val total: Int)

    internal companion object {
        private const val MARK = "page="
        private const val GALLERIES = 16
        private const val FILES = 50
        private const val MOMENT = 10 * 60_000L
        private val NUMBER = Regex("/s/[^/]+/\\d+-(\\d+)$")
        private val SHOWING = Regex("Showing ([\\d,.]+) - ([\\d,.]+) of ([\\d,.]+) images", RegexOption.IGNORE_CASE)

        /** The number of the page behind a link to it. */
        fun number(link: String) = NUMBER.find(link)?.groupValues?.get(1)?.toIntOrNull()

        /** Both sites share their galleries, but a page address leads to one of them. */
        fun id(gallery: HttpUrl): String? {
            val parts = gallery.pathSegments
            if (parts.getOrNull(0) != "g") return null
            val id = parts.getOrNull(1)?.toLongOrNull() ?: return null
            return "${gallery.host}-$id"
        }

        /** "Showing 1 - 20 of 1,234 images" */
        fun shown(page: Document): Shown? {
            val (first, last, total) = SHOWING.find(page.select(".gpc").text())?.destructured ?: return null
            fun String.number() = filter(Char::isDigit).toIntOrNull() ?: 0
            return Shown(first.number(), last.number(), total.number())
        }
    }
}
