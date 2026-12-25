package dev.errnolink.tsuzuki.data.track

import eu.kanade.tachiyomi.data.track.BaseTracker
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Its message is written for the reader. */
open class TrackerException(message: String) : IOException(message)

class TrackerSignInNeeded(message: String) : TrackerException(message)

/** The text of a failed parse quotes what it read, and that can be a token. So only the fact is passed on. */
internal inline fun <T> readingToken(block: () -> T): T = try {
    block()
} catch (_: SerializationException) {
    throw TrackerException("The site sent an answer the app cannot read.")
}

/** Marks a request with a new token that is not the login yet. */
class TrackerTrial(val token: TrackerToken)

fun Request.trying(token: TrackerToken?): Request =
    if (token == null) this else newBuilder()
        .tag(TrackerTrial::class.java, TrackerTrial(token))
        // An answer that is kept could be about the last person
        .cacheControl(CacheControl.FORCE_NETWORK)
        .build()

/**
 * Holds the login of one tracker and renews it with the app that got it.
 *
 * One renewal runs at a time: the sites take back the old refresh token when they give a new one, so a second renewal with
 * it would look like a refused login. A login is given up only when the site itself refuses it, and even then the tokens,
 * the account name and all links stay until the reader signs in again.
 */
internal class TrackerTokens<T : TrackerToken>(
    private val tracker: BaseTracker,
    private val owner: TrackerOwner,
    private val app: () -> TrackerApp,
    load: () -> T?,
    private val save: (T?) -> Unit,
    private val isExpired: (T) -> Boolean = { false },
    /** Null for a site without refresh tokens. */
    private val refresh: ((TrackerClient, T) -> Request)? = null,
    private val parse: (String, T) -> T = { _, old -> old },
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var held: T? = load()

    /** Counts sign-ins and log outs. A sign-in that finishes after a newer one, or after a log out, comes too late. */
    private var latest = 0

    /** Guards the login itself, and never waits for a site. */
    private val login = Any()

    /** The site answered a renewal a moment ago. Asking again before this would be a loop. */
    @Volatile
    private var quietUntil = 0L

    /**
     * [profile] asks the site who [token] belongs to, with a request that carries the new token itself ([trying]). Until
     * that is known nothing else uses the token, and a sign-in that fails leaves everything as it was.
     */
    suspend fun <P> signIn(token: suspend () -> T, profile: suspend (T) -> P, person: (P) -> TrackerPerson, keep: (T, P) -> Unit) {
        val mine = synchronized(login) { ++latest }
        val new = token()
        val found = profile(new)
        val signedIn = person(found)
        owner.makeRoomFor(signedIn)
        synchronized(login) {
            if (mine != latest) throw TrackerException(TrackerSignIn.cancelled())
            owner.check(signedIn)
            owner.keep(signedIn)
            hold(new)
            keep(new, found)
        }
        owner.bringBack(signedIn)
    }

    /** [clear] removes the account, and no late answer can bring it back. */
    fun signOut(clear: () -> Unit) = synchronized(login) {
        latest++
        owner.beforeLogOut()
        clear()
        hold(null)
    }

    private fun hold(token: T?) {
        held = token
        quietUntil = 0
        save(token)
    }

    fun userAgent(token: T): String = (app().issuerOf(token) ?: app().signIn).userAgent

    /** Sends the request of [chain] with a login, renewed when it is due or when the site no longer takes it. */
    fun proceed(chain: Interceptor.Chain, authorize: (Request, T) -> Request): Response {
        trial(chain)?.let { return chain.proceed(authorize(chain.request(), it)) }
        val token = current(chain)
        val response = chain.proceed(authorize(chain.request(), token))
        val justAsked = held === token && now() < quietUntil
        if (response.code != 401 || justAsked) return response
        response.close()
        return chain.proceed(authorize(chain.request(), renew(chain, token)))
    }

    @Suppress("UNCHECKED_CAST")
    private fun trial(chain: Interceptor.Chain): T? = chain.request().tag(TrackerTrial::class.java)?.token as T?

    fun current(chain: Interceptor.Chain): T {
        trial(chain)?.let { return it }
        val token = held ?: throw TrackerException(TrackerSignIn.notSignedIn(tracker))
        if (TrackerSignIn.isNeeded(tracker)) throw TrackerSignInNeeded(TrackerSignIn.needed(tracker))
        return if (isExpired(token)) renew(chain, token) else token
    }

    /** The site refused [token] for good. */
    fun refuse(token: T): Nothing {
        synchronized(login) { if (held === token) TrackerSignIn.require(tracker) }
        throw TrackerSignInNeeded(TrackerSignIn.needed(tracker))
    }

    @Synchronized
    private fun renew(chain: Interceptor.Chain, old: T): T {
        val latest = held ?: throw TrackerException(TrackerSignIn.notSignedIn(tracker))
        // Another request renewed it, or the reader signed in anew, while this one waited.
        if (latest !== old) return latest
        if (TrackerSignIn.isNeeded(tracker)) throw TrackerSignInNeeded(TrackerSignIn.needed(tracker))
        if (now() < quietUntil) return old
        if (refresh == null || old.refreshToken.isNullOrEmpty()) refuse(old)
        val client = app().issuerOf(old) ?: throw TrackerSignInNeeded(TrackerSignIn.cannotRenew(tracker))

        // Without a connection this throws, and nothing has changed.
        val (code, body) = chain.proceed(refresh.invoke(client, old)).use { it.code to it.body.string() }
        quietUntil = now() + QUIET_MILLIS
        if (code in 200..299) {
            val renewed = try {
                parse(body, old)
            } catch (_: SerializationException) {
                return old
            }
            return synchronized(login) {
                if (held === old) {
                    held = renewed
                    save(renewed)
                    renewed
                } else {
                    // Signed out or signed in anew meanwhile
                    held ?: throw TrackerException(TrackerSignIn.notSignedIn(tracker))
                }
            }
        }
        if (refused(code, body)) refuse(old)
        // The site has a problem of its own. The old token may still work, and the next request may renew it.
        return old
    }

    private fun refused(code: Int, body: String): Boolean = code == 401 || code == 400 && runCatching {
        (Json.parseToJsonElement(body) as JsonObject)["error"]!!.jsonPrimitive.content
    }.getOrNull() in setOf("invalid_grant", "invalid_client", "unauthorized_client")

    private companion object {
        const val QUIET_MILLIS = 60_000L
    }
}
