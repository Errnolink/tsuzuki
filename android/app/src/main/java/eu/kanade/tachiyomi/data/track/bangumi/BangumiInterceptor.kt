package eu.kanade.tachiyomi.data.track.bangumi

import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerOwner
import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.errnolink.tsuzuki.data.track.TrackerTokens
import eu.kanade.tachiyomi.data.track.bangumi.dto.BGMOAuth
import eu.kanade.tachiyomi.data.track.bangumi.dto.isExpired
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import uy.kohesive.injekt.injectLazy

class BangumiInterceptor(bangumi: Bangumi) : Interceptor {

    private val json: Json by injectLazy()

    private val tokens = TrackerTokens(
        tracker = bangumi,
        // A reader without a name of their own has their number as the name
        owner = TrackerOwner(bangumi) { setOf(TrackerPerson.id(it), TrackerPerson.name(it)) },
        app = { TrackerApps.current.bangumi },
        load = bangumi::restoreToken,
        save = bangumi::saveToken,
        isExpired = BGMOAuth::isExpired,
        refresh = { app, oauth -> BangumiApi.refreshTokenRequest(app, oauth.refreshToken!!) },
        parse = { body, old ->
            json.decodeFromString<BGMOAuth>(body).let { it.copy(refreshToken = it.refreshToken ?: old.refreshToken, userId = it.userId ?: old.userId, clientId = old.clientId) }
        },
    )

    override fun intercept(chain: Interceptor.Chain): Response = tokens.proceed(chain) { request, oauth ->
        request.newBuilder()
            .addHeader("Authorization", "Bearer ${oauth.accessToken}")
            .header("User-Agent", tokens.userAgent(oauth))
            .build()
    }

    suspend fun <P> signIn(
        token: suspend () -> BGMOAuth,
        profile: suspend (BGMOAuth) -> P,
        person: (P) -> TrackerPerson,
        keep: (BGMOAuth, P) -> Unit,
    ) = tokens.signIn(token, profile, person, keep)

    fun signOut(clear: () -> Unit) = tokens.signOut(clear)
}
