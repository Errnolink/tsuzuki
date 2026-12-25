package eu.kanade.tachiyomi.data.track.mangabaka

import android.net.Uri
import androidx.core.net.toUri
import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerClient
import dev.errnolink.tsuzuki.data.track.TrackerOAuth
import dev.errnolink.tsuzuki.data.track.nullIfNotFound
import dev.errnolink.tsuzuki.data.track.readingToken
import dev.errnolink.tsuzuki.data.track.trying
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaItem
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaItemResult
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaLibraryEntry
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaLibraryEntryResult
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaOAuth
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaSearchResult
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaUserProfile
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaUserProfileResponse
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.DELETE
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.network.parseAs
import eu.kanade.tachiyomi.util.PkceUtil
import eu.kanade.tachiyomi.util.lang.toLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.injectLazy
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import tachiyomi.domain.track.model.Track as DomainTrack

/** After Mihon's MangaBakaApi (Apache 2.0). https://mangabaka.org/developers */
class MangaBakaApi(
    private val trackerId: Long,
    baseClient: OkHttpClient,
    interceptor: MangaBakaInterceptor,
) {

    private val json: Json by injectLazy()

    private val client = baseClient.newBuilder()
        // The site takes 180 requests a minute, and only five at once beyond that pace
        .rateLimit(permits = 3)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", app().userAgent).build())
        }
        .build()

    private val authClient = client.newBuilder().addInterceptor(interceptor).build()

    suspend fun addLibManga(track: Track): Track = withIOContext {
        authClient.newCall(POST(libraryUrl(track.remote_id), body = track.toBody())).awaitSuccess().close()
        track
    }

    suspend fun updateLibManga(track: Track): Track = withIOContext {
        authClient.newCall(PUT(libraryUrl(track.remote_id), body = track.toBody())).awaitSuccess().close()
        track
    }

    suspend fun deleteLibManga(track: DomainTrack) {
        withIOContext {
            // Already gone is as good as deleted
            nullIfNotFound { authClient.newCall(DELETE(libraryUrl(track.remoteId))).awaitSuccess().close() }
        }
    }

    /** Null when the title is not on the reader's list. */
    suspend fun findLibManga(track: Track): Track? = withIOContext {
        val series = getSeries(track.remote_id)
        // A series that was merged into another one goes on under the new number
        val (id, entry) = listOfNotNull(series?.id, track.remote_id).distinct()
            .firstNotNullOfOrNull { id -> getLibraryEntry(id)?.let { id to it } }
            ?: return@withIOContext null

        Track.create(trackerId).apply {
            remote_id = id
            title = series?.chooseBestTitle() ?: track.title
            total_chapters = series?.finalChapter ?: track.total_chapters
            tracking_url = seriesUrl(id)
            status = statusOf(entry.state) ?: track.status
            score = entry.rating ?: 0.0
            started_reading_date = parseDate(entry.startDate)
            finished_reading_date = parseDate(entry.finishDate)
            last_chapter_read = entry.progressChapter ?: 0.0
            private = entry.isPrivate
        }
    }

    private suspend fun getLibraryEntry(id: Long): MangaBakaLibraryEntry? = nullIfNotFound {
        with(json) {
            authClient.newCall(GET(libraryUrl(id)))
                .awaitSuccess()
                .parseAs<MangaBakaLibraryEntryResult>()
                .data
        }
    }

    /** Null when the site has no such series any more. */
    private suspend fun getSeries(id: Long): MangaBakaItem? {
        var next = id
        repeat(MAX_MERGES) {
            val series = nullIfNotFound {
                with(json) {
                    client.newCall(GET("$API_BASE_URL/v1/series/$next"))
                        .awaitSuccess()
                        .parseAs<MangaBakaItemResult>()
                        .data
                }
            } ?: return null
            when (series.state) {
                "merged" -> next = series.mergedWith ?: return null
                "deleted" -> return null
                else -> return series
            }
        }
        return null
    }

    suspend fun search(query: String): List<TrackSearch> = withIOContext {
        val url = "$API_BASE_URL/v1/series/search".toUri().buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("type_not", "novel")
            .build()
        with(json) {
            client.newCall(GET(url.toString()))
                .awaitSuccess()
                .parseAs<MangaBakaSearchResult>()
                .data
                .map(::parseSearchItem)
        }
    }

    suspend fun getMangaDetails(id: Long): TrackSearch? = withIOContext { getSeries(id)?.let(::parseSearchItem) }

    suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata = withIOContext {
        val series = getSeries(track.remoteId) ?: throw Exception("Could not find manga")
        TrackMangaMetadata(
            remoteId = series.id,
            title = series.chooseBestTitle(),
            thumbnailUrl = series.cover?.x250?.x1,
            description = series.description?.trim(),
            authors = series.authors?.joinToString()?.ifEmpty { null },
            artists = series.artists?.joinToString()?.ifEmpty { null },
        )
    }

    private fun parseSearchItem(item: MangaBakaItem): TrackSearch = TrackSearch.create(trackerId).apply {
        remote_id = item.id
        title = item.chooseBestTitle()
        summary = item.description?.trim().orEmpty()
        score = item.rating?.toBigDecimal()?.setScale(2, RoundingMode.HALF_UP)?.toDouble() ?: -1.0
        cover_url = item.cover?.x250?.x1.orEmpty()
        tracking_url = seriesUrl(item.id)
        start_date = item.published?.startDate.orEmpty()
        publishing_status = item.status
        publishing_type = item.type.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        authors = item.authors.orEmpty()
        artists = item.artists.orEmpty()
        total_chapters = item.finalChapter
    }

    suspend fun getCurrentUser(trial: MangaBakaOAuth? = null): MangaBakaUserProfile = withIOContext {
        with(json) {
            authClient.newCall(GET("$API_BASE_URL/v1/my/profile").trying(trial))
                .awaitSuccess()
                .parseAs<MangaBakaUserProfileResponse>()
                .data
        }
    }

    suspend fun getAccessToken(code: String, codeVerifier: String): MangaBakaOAuth = withIOContext {
        val app = app()
        val body = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", app.id)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", app.callback)
            .build()
        with(json) {
            client.newCall(POST("$OAUTH_URL/token", body = body))
                .awaitSuccess()
                .let { readingToken { it.parseAs<MangaBakaOAuth>() } }
                .copy(clientId = app.id)
        }
    }

    /** Null takes a value away on the site. */
    private fun Track.toBody(): RequestBody = buildJsonObject {
        put("state", toApiStatus())
        put("is_private", private)
        put("progress_chapter", last_chapter_read.takeIf { it > 0 })
        put("rating", score.roundToInt().coerceIn(0, 100).takeIf { it > 0 })
        put("start_date", started_reading_date.takeIf { it > 0 }?.toLocalDate()?.toString())
        put("finish_date", finished_reading_date.takeIf { it > 0 }?.toLocalDate()?.toString())
    }.toString().toRequestBody(JSON_TYPE)

    /** The site names a day, as midnight in UTC. It is the same day here. */
    private fun parseDate(date: String?): Long = date?.substringBefore('T')
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.atStartOfDay(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        ?: 0L

    /** OkHttp must not send it a second time by itself: the site ends every login of an app that shows a used token. */
    private class Once(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    companion object {
        const val HOST = "mangabaka-auth"

        /** The site names itself in the callback. */
        const val ISSUER = "https://mangabaka.org/auth"

        private const val BASE_URL = "https://mangabaka.org"
        private const val API_BASE_URL = "https://api.mangabaka.org"
        private const val OAUTH_URL = "$ISSUER/oauth2"

        // Without openid the API takes no token at all
        private const val SCOPES = "openid offline_access library.read library.write"

        private const val MAX_MERGES = 5
        private val JSON_TYPE = "application/json".toMediaType()

        private fun app(): TrackerClient = TrackerApps.current.mangaBaka!!.signIn

        private fun libraryUrl(id: Long) = "$API_BASE_URL/v1/my/library/$id"

        private fun seriesUrl(id: Long) = "$BASE_URL/$id"

        fun authUrl(): Uri {
            val codes = PkceUtil.generateS256Codes()
            val session = TrackerOAuth.instance.begin(HOST, codes.codeVerifier)
            return "$OAUTH_URL/authorize".toUri().buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", app().id)
                .appendQueryParameter("redirect_uri", app().callback)
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", session.state)
                .appendQueryParameter("code_challenge", codes.codeChallenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .build()
        }

        fun refreshTokenRequest(app: TrackerClient, oauth: MangaBakaOAuth): Request = POST(
            "$OAUTH_URL/token",
            body = Once(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("client_id", app.id)
                    .add("refresh_token", oauth.refreshToken!!)
                    .build(),
            ),
        )
    }
}
