package dev.errnolink.tsuzuki.mangabaka.covers

import androidx.compose.runtime.Immutable
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.seconds

/** A series as MangaBaka knows it. */
@Immutable
@Serializable
data class BakaSeries(
    val id: Long,
    val title: String,
    /** manga, manhwa, manhua, oel or other. */
    val type: String? = null,
    val year: Int? = null,
    val authors: List<String> = emptyList(),
    val cover: String? = null,
    val rating: String? = null,
    val original: String? = null,
)

/** One picture of a series. [url] is the picture as it was handed in, [template] the way to smaller ones. */
@Immutable
@Serializable
data class BakaCover(
    val id: Long,
    val type: String,
    val index: String? = null,
    val number: Double? = null,
    val language: String? = null,
    val rating: String? = null,
    val url: String,
    val template: String? = null,
) {
    fun sized(width: Int): String = sized(template, width) ?: url

    companion object {
        /** The widths MangaBaka makes; it answers no others. */
        private val Widths = listOf(120, 180, 240, 280, 360, 480, 560, 720, 960)

        /** The address of the picture at least [width] px wide, or of the widest there is. */
        internal fun sized(template: String?, width: Int): String? =
            template?.replace("{width}", (Widths.firstOrNull { it >= width } ?: Widths.last()).toString())?.replace("{format}", "webp")
    }
}

/** A part of the pictures of a series, and the languages the whole has. */
class BakaPage(val covers: List<BakaCover>, val languages: List<String>, val hasNext: Boolean)

/** MangaBaka's open interface (https://mangabaka.org/developers). It needs no account, and none is sent. */
class MangaBaka(
    private val pictures: OkHttpClient = Injekt.get<NetworkHelper>().client,
    // It allows 180 requests a minute, and 30 searches.
    private val calls: OkHttpClient = pictures.newBuilder().rateLimit(3, 1.seconds).build(),
    private val searches: OkHttpClient = pictures.newBuilder().rateLimit(5, 10.seconds).build(),
) {

    /** The series a tracker's entry stands for, exact. [link] is the name of the tracker and the number there. */
    suspend fun linked(link: String): List<BakaSeries> = if (link.startsWith("$Own/")) {
        ask(calls, root.newBuilder().addPathSegments("series/${link.substringAfter('/')}").build()) { listOf(json.decodeFromString<OneDto>(it).data.series()) }.orEmpty()
    } else {
        bySource(link)
    }

    private suspend fun bySource(link: String): List<BakaSeries> = ask(calls, root.newBuilder().addPathSegment("source").addPathSegments(link).build()) {
        json.decodeFromString<LinkedDto>(it).data.series.map(SeriesDto::series)
    }.orEmpty().distinctBy { it.id }

    /** What could be meant by [title], best first. Novels can't be read here, so they are left out. */
    suspend fun search(title: String, ratings: Set<String>): List<BakaSeries> {
        val url = root.newBuilder().addPathSegments("series/search")
            .addQueryParameter("q", title).addQueryParameter("type_not", "novel").addQueryParameter("limit", "10")
            .apply { ratings.sorted().forEach { addQueryParameter("content_rating", it) } }
        return ask(searches, url.build()) { answer ->
            json.decodeFromString<SearchDto>(answer).data.filter { it.state == "active" }.map(SeriesDto::series)
        }.orEmpty()
    }

    /** Front covers only: no backs, banners or audiobooks. */
    suspend fun covers(series: Long, page: Int, languages: List<String> = emptyList(), except: List<String> = emptyList()): BakaPage {
        val url = root.newBuilder().addPathSegments("series/$series/images").addQueryParameter("limit", PageSize.toString()).addQueryParameter("page", page.toString())
        FrontCovers.forEach { url.addQueryParameter("type", it) }
        languages.forEach { url.addQueryParameter("language", it) }
        except.forEach { url.addQueryParameter("language_not", it) }
        return ask(calls, url.build()) { answer ->
            val images = json.decodeFromString<ImagesDto>(answer)
            BakaPage(images.data.mapNotNull(ImageDto::cover), images.languages, images.pagination.next != null)
        } ?: BakaPage(emptyList(), emptyList(), false)
    }

    /** The picture itself, for a cover that is set. */
    suspend fun picture(url: String): Response = pictures.newCall(GET(url, headers)).await().also {
        if (!it.isSuccessful) { it.close(); throw HttpException(it.code) }
    }

    /** Null when MangaBaka doesn't know it. When it asks to wait, one more try after that. */
    private suspend fun <T> ask(client: OkHttpClient, url: HttpUrl, read: (String) -> T): T? {
        val request: Request = GET(url, headers)
        repeat(2) { attempt ->
            var wait = 0L
            client.newCall(request).await().use { response ->
                when {
                    response.isSuccessful -> return read(response.body.string())
                    response.code == 404 -> return null
                    response.code == 429 && attempt == 0 -> wait = (response.header("Retry-After")?.toLongOrNull() ?: 10).coerceIn(1, 30)
                    else -> throw HttpException(response.code)
                }
            }
            delay(wait.seconds)
        }
        error("Not reached")
    }

    companion object {
        /** The one the app asks; its limits hold for the whole app. */
        @Volatile
        private var one: MangaBaka? = null
        internal var shared: MangaBaka
            get() = one ?: synchronized(this) { one ?: MangaBaka().also { one = it } }
            set(value) { one = value }

        /** The name of its own numbers among the links. */
        internal const val Own = "mangabaka"
        private val root = "https://api.mangabaka.org/v1/".toHttpUrl()
        private const val PageSize = 50
        private val FrontCovers = listOf("volume", "season", "other")
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
        private val headers = Headers.headersOf("User-Agent", "Tsuzuki v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})", "Accept", "application/json")
    }
}

@Serializable
private class OneDto(val data: SeriesDto)

@Serializable
private class LinkedDto(val data: LinkedDataDto)

@Serializable
private class LinkedDataDto(val series: List<SeriesDto> = emptyList())

@Serializable
private class SearchDto(val data: List<SeriesDto> = emptyList())

@Serializable
private class SeriesDto(
    val id: Long,
    val state: String = "active",
    @SerialName("merged_with") val mergedWith: Long? = null,
    val title: String,
    val type: String? = null,
    val year: Int? = null,
    val authors: List<String>? = null,
    val cover: PictureDto? = null,
    @SerialName("content_rating") val rating: String? = null,
    @SerialName("original_language") val original: String? = null,
) {
    // One that was merged into another lives on there.
    fun series() = BakaSeries(mergedWith ?: id, title, type, year, authors.orEmpty(), cover?.template, rating, original)
}

@Serializable
private class PictureDto(@SerialName("url_template") val template: String? = null, val raw: RawDto? = null)

@Serializable
private class RawDto(val url: String? = null)

@Serializable
private class ImagesDto(
    val data: List<ImageDto> = emptyList(),
    val pagination: PaginationDto = PaginationDto(),
    @SerialName("available_languages") val languages: List<String> = emptyList(),
)

@Serializable
private class PaginationDto(val next: String? = null)

@Serializable
private class ImageDto(
    val id: Long,
    val type: String,
    val index: String? = null,
    @SerialName("index_numeric") val number: Double? = null,
    val language: String? = null,
    @SerialName("content_rating") val rating: String? = null,
    val image: PictureDto? = null,
) {
    fun cover(): BakaCover? = image?.raw?.url?.let { BakaCover(id, type, index, number, language?.takeIf { it != "unknown" }, rating, it, image.template) }
}
