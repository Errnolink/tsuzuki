// Adapted from Neko (https://github.com/nekomangaorg/Neko), Apache License 2.0. Modified for Tsuzuki.
package exh.md.network

import dev.errnolink.tsuzuki.mangadex.MangaDexSessionNotification
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.data.track.myanimelist.dto.MALOAuth
import eu.kanade.tachiyomi.network.parseAs
import exh.md.utils.MdUtil
import exh.util.nullIfBlank
import kotlinx.serialization.SerializationException
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

class MangaDexAuthInterceptor(
    private val trackPreferences: TrackPreferences,
    private val mdList: MdList,
) : Interceptor {

    private var token = trackPreferences.trackToken(mdList).get().nullIfBlank()

    private var oauth: MALOAuth? = null
    private val refreshLock = Object()
    private var lastRefreshAt = 0L
    private var retryAfter = 0L

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        if (originalRequest.url.host != "api.mangadex.org") return chain.proceed(originalRequest)

        val issued = synchronized(refreshLock) {
            if (token.isNullOrEmpty()) return@synchronized null
            val current = oauth ?: MdUtil.loadOAuth(trackPreferences, mdList)?.also { oauth = it }
                ?: throw IOException("No authentication token")
            if (current.isExpired() || retryAfter != 0L) {
                refreshToken(chain, current) ?: throw IOException("No authentication token")
            } else {
                current
            }
        } ?: return chain.proceed(originalRequest)
        val authRequest = originalRequest.newBuilder()
            .addHeader("Authorization", "Bearer ${issued.accessToken}")
            .build()

        val response = chain.proceed(authRequest)
        val tokenIsExpired = response.headers["www-authenticate"]
            ?.contains("The access token expired") ?: false

        // Retry the request once with a new token in case it was not already refreshed
        // by the is expired check before.
        if (response.code == 401 && tokenIsExpired) {
            val newToken = try {
                refreshToken(chain, issued)
            } catch (e: IOException) {
                response.close()
                throw e
            }
            if (newToken != null && newToken !== issued) {
                response.close()
                val newRequest = originalRequest.newBuilder()
                    .addHeader("Authorization", "Bearer ${newToken.accessToken}")
                    .build()
                return chain.proceed(newRequest)
            }
        }

        return response
    }

    /**
     * Called when the user authenticates with MangaDex for the first time. Sets the refresh token
     * and the oauth object.
     */
    fun setAuth(oauth: MALOAuth?) = synchronized(refreshLock) {
        token = oauth?.accessToken
        this.oauth = oauth
        lastRefreshAt = 0L
        retryAfter = 0L
        MdUtil.saveOAuth(trackPreferences, mdList, oauth)
        if (oauth != null) MangaDexSessionNotification.dismiss()
    }

    private fun wasTokenRefreshedRecently(): Boolean {
        return lastRefreshAt != 0L &&
            System.currentTimeMillis() - lastRefreshAt < REFRESH_THROTTLE_MILLIS
    }

    private fun refreshToken(chain: Interceptor.Chain, stale: MALOAuth): MALOAuth? = synchronized(refreshLock) {
        val current = oauth ?: return null
        if (current !== stale) return current
        if (System.currentTimeMillis() < retryAfter) {
            throw IOException("MangaDex refresh is temporarily unavailable")
        }
        if (wasTokenRefreshedRecently()) {
            if (current.isExpired()) throw IOException("MangaDex access token expired")
            return current
        }

        var attempt = 0
        while (attempt < MAX_REFRESH_ATTEMPTS) {
            try {
                chain.proceed(MdUtil.refreshTokenRequest(current)).use { response ->
                    if (response.isSuccessful) {
                        val refreshed = with(MdUtil.jsonParser) { response.parseAs<MALOAuth>() }
                        setAuth(refreshed)
                        lastRefreshAt = System.currentTimeMillis()
                        return refreshed
                    }
                    if (MangaDexSessionNotification.isSessionRejected(response.code)) {
                        setAuth(null)
                        MangaDexSessionNotification.show()
                        return null
                    }
                }
            } catch (_: IOException) {
            } catch (_: SerializationException) {
                // Tsuzuki: its text quotes the answer, tokens included. The refresh token may be used up, so it is not sent again
                retryAfter = System.currentTimeMillis() + REFRESH_THROTTLE_MILLIS
                throw IOException("MangaDex sent a token answer the app cannot read; sign-in has been preserved")
            }
            if (attempt < MAX_REFRESH_ATTEMPTS - 1) {
                try {
                    Thread.sleep(RETRY_BACKOFF_MILLIS shl attempt)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            attempt++
        }

        retryAfter = System.currentTimeMillis() + TRANSIENT_BACKOFF_MILLIS
        throw IOException(
            "MangaDex token refresh failed after $MAX_REFRESH_ATTEMPTS attempts; sign-in has been preserved",
        )
    }

    companion object {
        const val MAX_REFRESH_ATTEMPTS = 4
        const val RETRY_BACKOFF_MILLIS = 500L
        private const val TRANSIENT_BACKOFF_MILLIS = 30_000L
        const val REFRESH_THROTTLE_MILLIS = 15 * 60 * 1000L
    }
}
