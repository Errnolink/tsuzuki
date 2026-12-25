package eu.kanade.tachiyomi.data.track.anilist

import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerOwner
import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.errnolink.tsuzuki.data.track.TrackerTokens
import eu.kanade.tachiyomi.data.track.anilist.dto.ALOAuth
import okhttp3.Interceptor
import okhttp3.Response

class AnilistInterceptor(anilist: Anilist) : Interceptor {

    // Tsuzuki: AniList has no refresh tokens. A login lasts a year, and only the site's own refusal ends it
    private val tokens = TrackerTokens(anilist, TrackerOwner(anilist) { setOf(TrackerPerson.id(it)) }, { TrackerApps.current.aniList }, anilist::loadOAuth, anilist::saveOAuth)

    override fun intercept(chain: Interceptor.Chain): Response {
        val oauth = tokens.current(chain)
        val request = chain.request().newBuilder()
            .addHeader("Authorization", "Bearer ${oauth.accessToken}")
            .header("User-Agent", tokens.userAgent(oauth))
            .build()

        val response = chain.proceed(request)
        if (!response.isTokenRefused()) return response
        response.close()

        // AniList is known to refuse a good token once and to take it a moment later
        Thread.sleep(SECOND_TRY_MILLIS)
        val second = chain.proceed(request)
        if (!second.isTokenRefused()) return second
        second.close()
        tokens.refuse(oauth)
    }

    private fun Response.isTokenRefused() =
        code == 401 || code == 400 && peekBody(64 * 1024).string().contains("Invalid token")

    suspend fun <P> signIn(
        token: suspend () -> ALOAuth,
        profile: suspend (ALOAuth) -> P,
        person: (P) -> TrackerPerson,
        keep: (ALOAuth, P) -> Unit,
    ) = tokens.signIn(token, profile, person, keep)

    fun signOut(clear: () -> Unit) = tokens.signOut(clear)

    private companion object {
        const val SECOND_TRY_MILLIS = 1_000L
    }
}
