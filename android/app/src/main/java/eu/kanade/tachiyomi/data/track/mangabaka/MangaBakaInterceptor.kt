package eu.kanade.tachiyomi.data.track.mangabaka

import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerOwner
import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.errnolink.tsuzuki.data.track.TrackerTokens
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaOAuth
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import uy.kohesive.injekt.injectLazy

class MangaBakaInterceptor(mangaBaka: MangaBaka) : Interceptor {

    private val json: Json by injectLazy()

    private val tokens = TrackerTokens(
        tracker = mangaBaka,
        owner = TrackerOwner(mangaBaka) { setOf(TrackerPerson.id(it)) },
        app = { TrackerApps.current.mangaBaka!! },
        load = mangaBaka::loadOAuth,
        save = mangaBaka::saveOAuth,
        isExpired = MangaBakaOAuth::isExpired,
        refresh = MangaBakaApi::refreshTokenRequest,
        parse = { body, old -> json.decodeFromString<MangaBakaOAuth>(body).copy(clientId = old.clientId) },
    )

    override fun intercept(chain: Interceptor.Chain): Response = tokens.proceed(chain) { request, oauth ->
        request.newBuilder()
            .header("Authorization", "Bearer ${oauth.accessToken}")
            .build()
    }

    suspend fun <P> signIn(
        token: suspend () -> MangaBakaOAuth,
        profile: suspend (MangaBakaOAuth) -> P,
        person: (P) -> TrackerPerson,
        keep: (MangaBakaOAuth, P) -> Unit,
    ) = tokens.signIn(token, profile, person, keep)

    fun signOut(clear: () -> Unit) = tokens.signOut(clear)
}
