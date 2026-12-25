package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.network.jsonMime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/** What the page of one image leads to. */
internal data class EhViewerImage(
    val image: String,
    /** Names the image server, so that a new try gets another one. */
    val otherServer: String?,
    /** The file as it was uploaded, when the image is a smaller copy. */
    val original: String?,
)

internal fun readViewer(page: Element): EhViewerImage? {
    val image = page.selectFirst("#img")?.attr("src")?.ifBlank { null } ?: return null
    val reload = page.select("#loadfail").attr("onclick").ifBlank { page.select("#img").attr("onerror") }
    return EhViewerImage(
        image = image,
        otherServer = Regex("nl\\('([^']+)'\\)").find(reload)?.groupValues?.get(1),
        original = page.select("a[href*=/fullimg]").firstOrNull()?.absUrl("href")
            ?.takeIf { it.toHttpUrlOrNull()?.let(EhGuard::isOriginalImage) == true },
    )
}

/**
 * Asks the site's API for the image of a page, the way its own pages turn. The answer is a fraction of the page itself.
 *
 * The first page of a gallery is still read as a page, because it holds the key. A gallery whose key fails twice stays
 * with pages, and after three failures in a row, whatever the gallery, the API is left alone until the app starts again.
 */
internal class EhShowPage {
    private class Key(val value: String, val api: HttpUrl)

    private val keys = bounded<Key>()
    private val failures = bounded<Int>()
    private var inARow = 0

    private fun <T> bounded() = object : LinkedHashMap<String, T>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>) = size > KEYS
    }

    val size get() = synchronized(this) { keys.size }

    /** Takes the key out of the page of an image. */
    fun learn(pageUrl: String, page: Element) {
        val gallery = PAGE.find(pageUrl.substringBefore('?'))?.groupValues?.get(2) ?: return
        val script = page.select("script").joinToString("\n") { it.data() }
        val key = Regex("var showkey\\s*=\\s*\"([^\"]+)\"").find(script)?.groupValues?.get(1) ?: return
        val api = Regex("var api_url\\s*=\\s*\"([^\"]+)\"").find(script)?.groupValues?.get(1)?.replace("\\/", "/")?.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && EhGuard.isSite(it) } ?: return
        synchronized(this) {
            if (inARow < 3 && (failures[gallery] ?: 0) < 2) keys[gallery] = Key(key, api)
        }
    }

    /** Null when the page has to be read as a page: no key yet, or another image server is wanted. */
    fun request(pageUrl: String, headers: Headers): Request? {
        val (imageKey, gallery, number) = PAGE.find(pageUrl)?.destructured ?: return null
        val key = synchronized(this) { keys[gallery] } ?: return null
        val body = buildJsonObject {
            put("method", "showpage")
            put("gid", gallery.toLong())
            put("page", number.toInt())
            put("imgkey", imageKey)
            put("showkey", key.value)
        }
        return Request.Builder().url(key.api).headers(headers).post(body.toString().toRequestBody(jsonMime)).build()
    }

    /** Null when the answer holds no image. Then the key is dropped, and the page itself brings a new one. */
    fun read(pageUrl: String, answer: String?): EhViewerImage? {
        val image = answer?.let(::parse)
        synchronized(this) {
            val gallery = PAGE.find(pageUrl)?.groupValues?.get(2)
            if (image != null) {
                inARow = 0
            } else if (gallery != null) {
                keys.remove(gallery)
                failures[gallery] = (failures[gallery] ?: 0) + 1
                if (++inARow >= 3) keys.clear()
            }
        }
        return image
    }

    /** The fields are pieces of the page: i3 the image, i6 the reload link, i7 the original. Which is which has moved before. */
    private fun parse(answer: String): EhViewerImage? {
        val fields = try {
            Json.parseToJsonElement(answer) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: return null
        val html = fields.filterKeys { it.matches(Regex("i\\d*")) }.values.mapNotNull(JsonElement::text)
        return readViewer(Jsoup.parse(html.joinToString("\n")))
    }

    private companion object {
        const val KEYS = 16
        val PAGE = Regex("^https://e[-x]hentai\\.org/s/([^/?]+)/(\\d+)-(\\d+)$")
    }
}

private fun JsonElement.text() = (this as? JsonPrimitive)?.contentOrNull
