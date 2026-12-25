package dev.errnolink.tsuzuki.data.track

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.Buffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** mangabaka.org as its developer pages describe it on 24 December 2026, down to the login it ends when a used token comes back. */
class FakeMangaBaka(private val clientId: String, private val callback: String) {
    class Sent(val method: String, val url: HttpUrl, val body: String, val oneShot: Boolean, val userAgent: String?) {
        override fun toString() = "$method ${url.encodedPath} $body"
    }

    val sent = CopyOnWriteArrayList<Sent>()
    val writes get() = sent.filter { it.url.host == "api.mangabaka.org" && it.method != "GET" }
    val renewals get() = sent.count { "grant_type=refresh_token" in it.body }

    @Volatile var user = "user-7" to "Mika"
    @Volatile var steps: Int? = 1
    @Volatile var defaultState: String? = "plan_to_read"

    /** The site is down for these addresses. */
    @Volatile var down: (String) -> Boolean = { false }
    @Volatile var expiresIn = 604_800L

    val library = ConcurrentHashMap<Long, JsonObject>()
    val series = ConcurrentHashMap<Long, String>()

    private class Grant(val challenge: String, val scope: String)

    private val codes = mutableMapOf<String, Grant>()
    private val access = ConcurrentHashMap<String, String>()
    private var refresh: String? = null
    private val retired = mutableSetOf<String>()
    private var issued = 0

    fun series(id: Long, title: String, status: String = "releasing", total: String? = null, state: String = "active", mergedWith: Long? = null) {
        series[id] = """{"id":$id,"state":"$state","merged_with":$mergedWith,"title":"$title","cover":{"url_template":null,"x250":{"x1":"https://img.invalid/$id"}},
            "authors":["A. Writer"],"artists":null,"description":" A story. ","published":{"start_date":"2013-05-18","end_date":null},"status":"$status","type":"manga",
            "rating":70.425,"total_chapters":${total?.let { "\"$it\"" }},
            "titles":[{"language":"ko","traits":["native"],"title":"native $title","note":null,"is_primary":true},{"language":"en","traits":["official"],"title":"$title","note":null,"is_primary":true}]}"""
    }

    fun entry(id: Long, json: String) { library[id] = Json.parseToJsonElement(json).jsonObject }

    /** The reader opens [url] and presses "Allow". */
    fun allow(url: String): Map<String, String?> {
        val asked = url.toHttpUrl()
        check(asked.host == "mangabaka.org" && asked.encodedPath == "/auth/oauth2/authorize") { asked }
        check(asked.queryParameter("client_id") == clientId)
        check(asked.queryParameter("redirect_uri") == callback)
        check(asked.queryParameter("response_type") == "code")
        check(asked.queryParameter("code_challenge_method") == "S256")
        val code = "code-${++issued}"
        codes[code] = Grant(asked.queryParameter("code_challenge")!!, asked.queryParameter("scope")!!)
        return mapOf("code" to code, "state" to asked.queryParameter("state"), "iss" to "https://mangabaka.org/auth")
    }

    fun endAccess() = access.clear()

    @Synchronized
    fun answer(request: Request): Pair<Int, String>? {
        if (request.url.host !in setOf("mangabaka.org", "api.mangabaka.org")) return null
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        sent += Sent(request.method, request.url, body, request.body?.isOneShot() == true, request.header("User-Agent"))
        val path = request.url.encodedPath
        if (down(path)) return 503 to """{"status":503,"message":"Down"}"""
        if (path == "/auth/oauth2/token") return token("https://x.invalid/?$body".toHttpUrl())
        val open = Regex("/v1/series/(\\d+)").matchEntire(path)
        if (open != null) return series[open.groupValues[1].toLong()]?.let { 200 to """{"status":200,"data":$it}""" } ?: notFound
        if (path == "/v1/series/search") {
            val q = request.url.queryParameter("q")!!
            if (request.url.queryParameterNames != setOf("q", "type_not")) return 400 to """{"status":400,"message":"Validation error"}"""
            return 200 to """{"status":200,"pagination":{},"data":[${series.values.filter { q in it && "\"active\"" in it }.joinToString()}]}"""
        }
        val token = request.header("Authorization")?.removePrefix("Bearer ")
        if (token == null || !access.containsKey(token)) return 401 to """{"status":401,"message":"Unauthorized"}"""
        if (path == "/v1/my/profile") {
            return 200 to """{"status":200,"data":{"id":"${user.first}","nickname":${user.second.let { "\"$it\"" }},"role":"user","rating_steps":$steps,"library_default_state":${defaultState?.let { "\"$it\"" }}}}"""
        }
        return library(request.method, Regex("/v1/my/library/(\\d+)").matchEntire(path)!!.groupValues[1].toLong(), body, request.header("Content-Type") ?: request.body?.contentType()?.toString())
    }

    private fun library(method: String, id: Long, body: String, type: String?): Pair<Int, String> {
        val old = library[id]
        if (method == "POST" && old == null || method != "POST" && old != null) {
            when (method) {
                "GET" -> return 200 to """{"status":200,"data":$old}"""
                "DELETE" -> library.remove(id)
                else -> {
                    check(type!!.startsWith("application/json")) { type }
                    library[id] = JsonObject(old.orEmpty() + Json.parseToJsonElement(body).jsonObject.mapValues { (key, value) -> stored(key, value) })
                }
            }
            return (if (method == "POST") 201 else 200) to """{"status":200,"data":true}"""
        }
        return if (method == "POST") 409 to """{"status":409,"message":"Conflict"}""" else notFound
    }

    private fun stored(key: String, value: JsonElement): JsonElement = when (key) {
        "start_date", "finish_date" -> if (value == JsonNull) value else {
            val day = (value as JsonPrimitive).content
            check(Regex("\\d{4}-\\d\\d-\\d\\d").matches(day)) { day }
            JsonPrimitive("${day}T00:00:00.000Z")
        }
        "is_private" -> value.also { checkNotNull((it as JsonPrimitive).booleanOrNull) }
        "rating" -> value.also { check(it == JsonNull || (it as JsonPrimitive).content.toInt() in 1..100) }
        "state", "progress_chapter" -> value
        else -> error("The site does not know $key")
    }

    private fun token(form: HttpUrl): Pair<Int, String> {
        if (form.queryParameter("client_id") != clientId) return 400 to """{"error":"invalid_client"}"""
        if (form.queryParameter("grant_type") == "refresh_token") {
            val used = form.queryParameter("refresh_token")!!
            if (used in retired) { access.clear(); refresh = null }
            if (used != refresh) return 400 to """{"error":"invalid_grant","error_description":"no"}"""
            retired += used
            return issue()
        }
        val grant = codes.remove(form.queryParameter("code")) ?: return 400 to """{"error":"invalid_grant"}"""
        val hash = MessageDigest.getInstance("SHA-256").digest(form.queryParameter("code_verifier").orEmpty().toByteArray())
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(hash) != grant.challenge) return 401 to """{"error":"invalid_request"}"""
        if (form.queryParameter("redirect_uri") != callback) return 400 to """{"error":"invalid_grant"}"""
        check(grant.scope.split(' ').toSet() == setOf("openid", "offline_access", "library.read", "library.write")) { grant.scope }
        return issue()
    }

    private fun issue(): Pair<Int, String> {
        val n = ++issued
        access["access-$n"] = user.first
        refresh = "refresh-$n"
        val ends = System.currentTimeMillis() / 1000 + expiresIn
        return 200 to """{"access_token":"access-$n","token_type":"Bearer","expires_in":$expiresIn,"expires_at":$ends,"refresh_token":"refresh-$n","scope":"openid","id_token":"id"}"""
    }

    private companion object {
        val notFound = 404 to """{"status":404,"message":"NOT_FOUND"}"""
    }
}
