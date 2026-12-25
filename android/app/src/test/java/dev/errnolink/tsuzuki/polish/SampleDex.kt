package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** A title that only the stand-in for MangaDex knows, and its fifth chapter. */
internal const val NewDexId = "0a1b2c3d-1111-4a4a-8b8b-000000000010"
internal fun newChapter(number: Int) = "0a1b2c3d-2222-4a4a-8b8b-%012d".format(number)
internal const val NewTitle = "The Tide Pool Post Office"

/** The gallery site as its extension offers it. */
internal fun RenderApplication.gallerySource() = SampleSource("E-Hentai", "all", 0, art, "https://e-hentai.org").apply {
    describes = { it.title = "Studies of Harbour Light"; it.author = "Ona Vell" }
    answer = { listOf(SChapter.create().apply { url = "/g/1234567/0123456789/"; name = "Chapter"; chapter_number = 1f }) }
}

/** Stands in for the servers of MangaDex, which no test may ask. */
internal object SampleDex : Interceptor {
    /** The address part it keeps waiting, or everything with an empty one. */
    @Volatile var waits: String? = null

    /** The code it answers with instead, or 0 for no connection at all. */
    @Volatile var fails: Int? = null
    @Volatile var title: String = NewTitle
    @Volatile var chapters: Int = 24
    @Volatile var cover: File? = null

    /** The ids it knows. Another one is a title that is gone. */
    val known: MutableSet<String> = mutableSetOf(NewDexId)
    val asked = CopyOnWriteArrayList<String>()

    fun forget() {
        waits = null; fails = null; title = NewTitle; chapters = 24; asked.clear()
        known.clear(); known += NewDexId
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!url.host.endsWith("mangadex.org")) return chain.proceed(chain.request())
        asked += url.encodedPath
        while (waits?.let { it in url.encodedPath } == true) {
            if (chain.call().isCanceled()) throw IOException("Canceled")
            Thread.sleep(5)
        }
        fun answer(code: Int, body: ByteArray, type: String = "application/json") = Response.Builder()
            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-").body(body.toResponseBody(type.toMediaType())).build()
        fails?.let { if (it == 0) throw IOException("No connection") else return answer(it, ByteArray(0)) }
        val path = url.pathSegments
        if (url.host.startsWith("uploads")) return cover?.let { answer(200, it.readBytes(), "image/png") } ?: answer(404, ByteArray(0))
        val id = path.getOrNull(1).orEmpty()
        val body = when {
            path[0] == "manga" && path.getOrNull(2) == "feed" -> feed(id)
            path[0] == "manga" && path.getOrNull(2) == "aggregate" -> buildJsonObject { put("result", "ok"); putJsonObject("volumes") {} }
            path[0] == "manga" && id in known -> title(id)
            path[0] == "chapter" && (1..chapters).any { newChapter(it) == id } -> buildJsonObject {
                put("result", "ok")
                putJsonObject("data") { chapter(NewDexId, id.takeLast(12).toInt()) }
            }
            path[0] == "statistics" -> buildJsonObject { putJsonObject("statistics") {} }
            else -> return answer(404, ByteArray(0))
        }
        return answer(200, body.toString().toByteArray())
    }

    private fun title(id: String) = buildJsonObject {
        put("result", "ok")
        putJsonObject("data") {
            put("id", id); put("type", "manga")
            putJsonObject("attributes") {
                putJsonObject("title") { put("en", title) }
                putJsonArray("altTitles") {}
                putJsonObject("description") {
                    put(
                        "en",
                        "Twice a day the sea leaves a post office behind. Mirela sorts what the tide brings: apologies, birthday cards and one letter " +
                            "that is addressed to her, posted forty years before she was born.\n\nShe has until the water comes back to answer it.",
                    )
                }
                putJsonObject("links") {}
                put("originalLanguage", "ja"); put("lastVolume", ""); put("lastChapter", ""); put("contentRating", "safe")
                put("publicationDemographic", null as String?); put("status", "ongoing"); put("year", 2024)
                putJsonArray("tags") {
                    listOf("Slice of Life", "Fantasy").forEach { name ->
                        addJsonObject { put("id", name); putJsonObject("attributes") { putJsonObject("name") { put("en", name) } } }
                    }
                }
            }
            putJsonArray("relationships") {
                addJsonObject { put("id", "a"); put("type", "author"); putJsonObject("attributes") { put("name", "Mirela Castell") } }
                addJsonObject { put("id", "c"); put("type", "cover_art"); putJsonObject("attributes") { put("fileName", "cover.png") } }
            }
        }
    }

    private fun feed(id: String) = buildJsonObject {
        put("limit", 500); put("offset", 0); put("total", chapters)
        putJsonArray("data") { (chapters downTo 1).forEach { addJsonObject { chapter(id, it) } } }
    }

    private fun JsonObjectBuilder.chapter(manga: String, number: Int) {
        put("id", newChapter(number)); put("type", "chapter")
        putJsonObject("attributes") {
            put("title", "Letter $number"); put("volume", null as String?); put("chapter", "$number"); put("translatedLanguage", "en")
            put("externalUrl", null as String?); put("pages", 20); put("version", 1)
            listOf("createdAt", "updatedAt", "publishAt", "readableAt").forEach { put(it, "2025-03-%02dT10:00:00+00:00".format(1 + number % 28)) }
        }
        putJsonArray("relationships") {
            addJsonObject { put("id", manga); put("type", "manga") }
            addJsonObject { put("id", "g"); put("type", "scanlation_group"); putJsonObject("attributes") { put("name", "Sample Press") } }
        }
    }
}
