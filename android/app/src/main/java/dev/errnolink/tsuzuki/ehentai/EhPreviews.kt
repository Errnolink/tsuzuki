package dev.errnolink.tsuzuki.ehentai

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.File
import java.io.IOException

/**
 * The small pictures of a gallery's pages. What they are read from is taken from TachiyomiSY's page previews (Apache 2.0).
 *
 * Every page of the site that shows thumbnails is read when it passes by, for the details of a gallery or for its page
 * list, so a gallery that was just opened needs no request for them. What was read is kept on disk, like the pictures.
 */
class EhPreviews(private val folder: () -> File?) {
    /**
     * Where the picture of a page is: a part of [sheet], which holds those of many pages side by side, or all of it when
     * [width] is 0.
     */
    data class Thumbnail(val sheet: String, val left: Int = 0, val width: Int = 0, val height: Int = 0) {
        val shape: Float? get() = if (width > 0 && height > 0) width / height.toFloat() else null
    }

    private class Gallery(var total: Int, var perPage: Int, val thumbnails: MutableMap<Int, Thumbnail>)

    private val known = object : LinkedHashMap<String, Gallery?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Gallery?>) = size > GALLERIES
    }
    private val lock = Mutex()

    /** Reads the thumbnails on any page of a gallery. */
    fun seen(page: Document) {
        val id = EhPageList.id(page.location().ifEmpty { return }.toHttpUrl()) ?: return
        val shown = EhPageList.shown(page) ?: return
        val read = read(page).ifEmpty { return }
        synchronized(known) {
            val gallery = gallery(id) ?: Gallery(shown.total, 0, mutableMapOf()).also { known[id] = it }
            gallery.total = shown.total
            // The last page can hold fewer
            if (shown.last < shown.total || shown.first == 1) gallery.perPage = shown.last - shown.first + 1
            gallery.thumbnails += read
            save(id, gallery)
        }
    }

    /** What is known without a request. */
    fun known(gallery: HttpUrl, page: Int): Thumbnail? = synchronized(known) { stored(gallery)?.thumbnails?.get(page) }

    /** @param fetch loads a page of the gallery and hands it to [seen]. */
    suspend fun total(gallery: HttpUrl, fetch: suspend (String) -> Unit): Int {
        fun total() = synchronized(known) { stored(gallery)?.total }
        return total() ?: lock.withLock {
            total() ?: run {
                fetch(address(gallery, 0))
                total() ?: throw IOException("The gallery shows no thumbnails")
            }
        }
    }

    /**
     * @param not an address that is known to be dead, so that it is looked up anew.
     * @param fetch loads a page of the gallery and hands it to [seen].
     */
    suspend fun thumbnail(gallery: HttpUrl, page: Int, not: Thumbnail? = null, fetch: suspend (String) -> Unit): Thumbnail {
        fun find() = known(gallery, page)?.takeIf { it != not }
        fun place() = synchronized(known) { stored(gallery)?.perPage?.takeIf { it > 0 }?.let { (page - 1) / it } }
        // One at a time: the pictures of a row are wanted together and mostly share a page of the site
        return find() ?: lock.withLock {
            find()?.let { return@withLock it }
            val asked = place() ?: 0
            fetch(address(gallery, asked))
            // The account now shows another number of thumbnails per page
            if (find() == null) place()?.takeIf { it != asked }?.let { fetch(address(gallery, it)) }
            find() ?: throw IOException("Page $page has no thumbnail")
        }
    }

    private fun address(gallery: HttpUrl, thumbnails: Int) =
        gallery.newBuilder().setQueryParameter("p", thumbnails.toString()).build().toString()

    private fun stored(gallery: HttpUrl) = EhPageList.id(gallery)?.let(::gallery)

    private fun gallery(id: String): Gallery? {
        known[id]?.let { return it }
        return load(id)?.also { known[id] = it }
    }

    private fun load(id: String): Gallery? = runCatching {
        val lines = file(id)!!.readLines()
        val (total, perPage) = lines.first().split(' ').map { it.toInt() }
        val thumbnails = lines.drop(1).associate { line ->
            val (page, left, width, height, sheet) = line.split(' ', limit = 5)
            page.toInt() to Thumbnail(sheet, left.toInt(), width.toInt(), height.toInt())
        }
        Gallery(total, perPage, thumbnails.toMutableMap())
    }.getOrNull()

    private fun save(id: String, gallery: Gallery) {
        runCatching {
            val file = file(id) ?: return
            val new = !file.exists()
            file.parentFile!!.mkdirs()
            file.writeText(
                "${gallery.total} ${gallery.perPage}\n" +
                    gallery.thumbnails.entries.joinToString("\n") { (page, it) -> "$page ${it.left} ${it.width} ${it.height} ${it.sheet}" },
            )
            if (new) file.parentFile!!.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(FILES).forEach { it.delete() }
        }
    }

    private fun file(id: String) = runCatching { folder() }.getOrNull()?.let { File(it, id) }

    internal companion object {
        private const val GALLERIES = 16
        private const val FILES = 200
        private val WIDTH = Regex("(?<![-\\w])width:\\s*(\\d+)px")
        private val HEIGHT = Regex("(?<![-\\w])height:\\s*(\\d+)px")
        private val SHEET = Regex("url\\([\"']?([^\"')]+)[\"']?\\)\\s*(?:-(\\d+)px)?")

        /** The thumbnails on a page by page number, whether they stand on a sheet or each on its own. */
        fun read(page: Document): Map<Int, Thumbnail> = page.select("#gdt a[href]").mapNotNull { link ->
            val number = EhPageList.number(link.attr("href")) ?: return@mapNotNull null
            // The site had the style on the link's picture, on a box in it and on a box around it
            val boxes = link.select("[style]") + listOfNotNull(link.parent()?.takeIf { it.id() != "gdt" && it.hasAttr("style") })
            val thumbnail = boxes.firstNotNullOfOrNull(::onSheet)
                ?: link.selectFirst("img[src]")?.absUrl("src")?.takeIf { it.startsWith("http") && !it.endsWith("/blank.gif") }?.let(::Thumbnail)
                ?: return@mapNotNull null
            number to thumbnail
        }.toMap()

        private fun onSheet(box: Element): Thumbnail? {
            val style = box.attr("style")
            val (sheet, left) = SHEET.find(style)?.destructured ?: return null
            val width = WIDTH.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            val height = HEIGHT.find(style)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return Thumbnail(sheet, left.toIntOrNull() ?: 0, width, height).takeIf { sheet.startsWith("http") }
        }
    }
}
