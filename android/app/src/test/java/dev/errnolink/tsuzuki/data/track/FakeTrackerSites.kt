package dev.errnolink.tsuzuki.data.track

import okhttp3.Call
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * AniList, MyAnimeList, Shikimori and Bangumi in one, as far as a sign-in goes. Every site knows its apps, gives each login
 * to one app, renews it only for that app, and takes back a refresh token once it was used.
 */
class FakeTrackerSites {
    enum class Mood { Fine, Offline, Down, Silent }

    class Sent(val host: String, val path: String, val form: Map<String, String>, val token: String?, val userAgent: String?)

    @Volatile var mood = Mood.Fine
    val sent = CopyOnWriteArrayList<Sent>()

    /** Codes and refresh tokens, each with the id of the app it belongs to. */
    val codes = mutableMapOf<String, String>()
    val refreshTokens = mutableMapOf<String, String>()
    val accessTokens = mutableSetOf<String>()
    val secrets = mutableMapOf<String, String>()
    val callbacks = mutableMapOf<String, String>()

    /** Who is signed in on the site's own page: a new login is theirs. */
    @Volatile var person = Person(7, "reader-new")
    val owners = ConcurrentHashMap<String, Person>()

    /** Runs before the site tells whose login a token is. */
    @Volatile var beforeProfile: (String) -> Unit = {}

    class Person(val id: Long, val name: String)

    /** AniList refuses a good token this many times. */
    @Volatile var hiccups = 0

    /** What a new token looks like, to let the site send nonsense. */
    var tokenAnswer: (String) -> String = { it }
    private var issued = 0

    /** Another site, asked first. Null: not its address. */
    @Volatile var other: (Request) -> Pair<Int, String>? = { null }

    fun renewals() = sent.count { it.form["grant_type"] == "refresh_token" }

    val client = OkHttpClient.Builder().addInterceptor(::run).build()

    /** Runs the interceptors that the app added after this one, and answers in place of the network. */
    private fun run(chain: Interceptor.Chain): Response {
        val call = chain.call()
        val client = call.javaClass.getMethod("getClient").invoke(call) as OkHttpClient
        return End(chain, chain.request(), client.interceptors.drop(1), arrayOf(null)).proceed(chain.request())
    }

    private inner class End(
        private val real: Interceptor.Chain,
        private val request: Request,
        private val rest: List<Interceptor>,
        private val open: Array<String?>,
    ) : Interceptor.Chain by real {
        override fun request() = request
        override fun call(): Call = real.call()
        override fun proceed(request: Request): Response {
            rest.firstOrNull()?.let { return it.intercept(End(real, request, rest.drop(1), open)) }
            // OkHttp refuses to go on while an earlier answer is open.
            check(open[0] == null) { "The answer of ${open[0]} is still open" }
            val (code, body) = answer(request)
            open[0] = request.url.encodedPath
            val source = object : ForwardingSource(Buffer().writeUtf8(body) as Source) {
                override fun close() { open[0] = null; super.close() }
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("-")
                .body(source.buffer().asResponseBody("application/json".toMediaType())).build()
        }

        private fun answer(request: Request): Pair<Int, String> {
            val form = (request.body as? FormBody)?.let { form -> (0 until form.size).associate { form.name(it) to form.value(it) } }.orEmpty()
            val token = request.header("Authorization")?.removePrefix("Bearer ")
            sent += Sent(request.url.host, request.url.encodedPath, form, token, request.header("User-Agent"))
            when (mood) {
                Mood.Fine -> Unit
                Mood.Offline -> throw IOException("Unable to resolve host")
                Mood.Down -> return 503 to "<html>Down</html>"
                Mood.Silent -> while (true) { if (call().isCanceled()) throw IOException("Canceled"); Thread.sleep(10) }
            }
            other(request)?.let { return it }
            if (token != null) beforeProfile(token)
            val owner = token?.let { owners[it] } ?: Person(7, "reader-new")
            return when (request.url.host to request.url.encodedPath) {
                "myanimelist.net" to "/v1/oauth2/token" -> token(form, refusal = 401 to """{"error":"invalid_request","message":"The refresh token is invalid."}""")
                "shikimori.io" to "/oauth/token" -> token(form, refusal = 400 to """{"error":"invalid_grant"}""")
                "bgm.tv" to "/oauth/access_token" -> token(form, refusal = 400 to """{"error":"invalid_grant","error_description":"Invalid refresh token"}""")
                "graphql.anilist.co" to "/" -> if (token in accessTokens && hiccups-- <= 0) {
                    200 to """{"data":{"Viewer":{"id":${owner.id},"name":"${owner.name}","mediaListOptions":{"scoreFormat":"POINT_100"}}}}"""
                } else {
                    400 to """{"errors":[{"message":"Invalid token","status":400}],"data":null}"""
                }
                else -> if (token in accessTokens) {
                    200 to """{"id":${owner.id},"name":"${owner.name}","username":"${owner.name}","nickname":"${owner.name}"}"""
                } else {
                    401 to """{"error":"invalid_token"}"""
                }
            }
        }
    }

    @Synchronized
    private fun token(form: Map<String, String>, refusal: Pair<Int, String>): Pair<Int, String> {
        val app = form["client_id"]
        if (secrets[app].orEmpty() != form["client_secret"].orEmpty()) return 401 to """{"error":"invalid_client"}"""
        if (form["redirect_uri"].let { it != null && it != callbacks[app] }) return 400 to """{"error":"redirect_uri_mismatch"}"""
        val owner = if (form["grant_type"] == "refresh_token") refreshTokens.remove(form["refresh_token"]) else codes.remove(form["code"])
        if (owner == null || owner != app) return refusal
        val n = ++issued
        accessTokens += "new-access-$n"
        owners["new-access-$n"] = person
        refreshTokens["new-refresh-$n"] = app
        return 200 to tokenAnswer(
            """{"access_token":"new-access-$n","token_type":"Bearer","created_at":${System.currentTimeMillis() / 1000},"expires_in":86400,"refresh_token":"new-refresh-$n","user_id":7}""",
        )
    }
}
