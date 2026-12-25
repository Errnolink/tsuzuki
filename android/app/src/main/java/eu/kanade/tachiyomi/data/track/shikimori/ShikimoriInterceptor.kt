package eu.kanade.tachiyomi.data.track.shikimori

import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerOwner
import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.errnolink.tsuzuki.data.track.TrackerTokens
import eu.kanade.tachiyomi.data.track.shikimori.dto.SMOAuth
import eu.kanade.tachiyomi.data.track.shikimori.dto.isExpired
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import uy.kohesive.injekt.injectLazy

class ShikimoriInterceptor(shikimori: Shikimori) : Interceptor {

    private val json: Json by injectLazy()

    private val tokens = TrackerTokens(
        tracker = shikimori,
        owner = TrackerOwner(shikimori) { setOf(TrackerPerson.id(it)) },
        app = { TrackerApps.current.shikimori },
        load = shikimori::restoreToken,
        save = shikimori::saveToken,
        isExpired = SMOAuth::isExpired,
        refresh = { app, oauth -> ShikimoriApi.refreshTokenRequest(app, oauth.refreshToken!!) },
        parse = { body, old ->
            json.decodeFromString<SMOAuth>(body).let { it.copy(refreshToken = it.refreshToken ?: old.refreshToken, clientId = old.clientId) }
        },
    )

    override fun intercept(chain: Interceptor.Chain): Response = tokens.proceed(chain) { request, oauth ->
        request.newBuilder()
            .addHeader("Authorization", "Bearer ${oauth.accessToken}")
            .header("User-Agent", tokens.userAgent(oauth))
            .build()
    }

    suspend fun <P> signIn(
        token: suspend () -> SMOAuth,
        profile: suspend (SMOAuth) -> P,
        person: (P) -> TrackerPerson,
        keep: (SMOAuth, P) -> Unit,
    ) = tokens.signIn(token, profile, person, keep)

    fun signOut(clear: () -> Unit) = tokens.signOut(clear)
}
