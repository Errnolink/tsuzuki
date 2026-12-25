package eu.kanade.tachiyomi.data.track.myanimelist

import dev.errnolink.tsuzuki.data.track.TrackerApps
import dev.errnolink.tsuzuki.data.track.TrackerOwner
import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.errnolink.tsuzuki.data.track.TrackerTokens
import eu.kanade.tachiyomi.data.track.myanimelist.dto.MALOAuth
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import uy.kohesive.injekt.injectLazy
import java.io.IOException

class MyAnimeListInterceptor(myanimelist: MyAnimeList) : Interceptor {

    private val json: Json by injectLazy()

    private val tokens = TrackerTokens(
        tracker = myanimelist,
        owner = TrackerOwner(myanimelist) { setOf(TrackerPerson.name(it)) },
        app = { TrackerApps.current.myAnimeList },
        load = myanimelist::loadOAuth,
        save = myanimelist::saveOAuth,
        isExpired = MALOAuth::isExpired,
        refresh = MyAnimeListApi::refreshTokenRequest,
        parse = { body, old -> json.decodeFromString<MALOAuth>(body).copy(clientId = old.clientId) },
    )

    override fun intercept(chain: Interceptor.Chain): Response = tokens.proceed(chain) { request, oauth ->
        request.newBuilder()
            .addHeader("Authorization", "Bearer ${oauth.accessToken}")
            // TODO(antsy): Add back custom user agent when they stop blocking us for no apparent reason
            // .header("User-Agent", "Komikku v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})")
            .build()
    }

    suspend fun <P> signIn(
        token: suspend () -> MALOAuth,
        profile: suspend (MALOAuth) -> P,
        person: (P) -> TrackerPerson,
        keep: (MALOAuth, P) -> Unit,
    ) = tokens.signIn(token, profile, person, keep)

    fun signOut(clear: () -> Unit) = tokens.signOut(clear)
}

class MALTitleNotApproved : IOException("MAL: This title can't be added because it is waiting for approval.")
