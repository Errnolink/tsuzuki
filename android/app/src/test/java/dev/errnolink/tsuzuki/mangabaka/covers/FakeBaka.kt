package dev.errnolink.tsuzuki.mangabaka.covers

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.CopyOnWriteArrayList

internal class Answer(val code: Int, val body: ByteArray, val retryAfter: Int? = null) {
    constructor(code: Int, body: String) : this(code, body.toByteArray())
}

/** Stands in for MangaBaka, which no test may ask. Its [answers] never leave the process. */
internal class FakeBaka(var answers: (HttpUrl) -> Answer = ::nothing) {
    val asked = CopyOnWriteArrayList<HttpUrl>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        check(url.host in setOf("api.mangabaka.org", "images.mangabaka.dev")) { "Asked $url" }
        asked += url
        val answer = answers(url)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(answer.code).message("")
            .apply { answer.retryAfter?.let { header("Retry-After", it.toString()) } }
            .body(answer.body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    // The limits need a clock that runs, which tests on the phone's classes don't have.
    val api = MangaBaka(client, client, client)

    companion object {
        fun recorded(name: String) = Answer(200, FakeBaka::class.java.getResource("/mangabaka/$name.json")!!.readBytes())
        fun nothing(url: HttpUrl) = if (url.encodedPath.endsWith("/search")) Answer(200, """{"status":200,"data":[]}""") else Answer(404, """{"status":404,"message":"NOT_FOUND"}""")

        /** MangaBaka's own answers of 24 December 2026 for one series, without what isn't read here. */
        fun witch(url: HttpUrl): Answer {
            val path = url.encodedPath.removePrefix("/v1/")
            val page = url.queryParameter("page")
            return when {
                path == "source/anilist/98263" -> recorded("linked")
                path == "series/2409" -> recorded("series")
                path == "series/search" -> recorded("search")
                path == "series/2409/images" -> when {
                    url.queryParameterValues("language").isNotEmpty() -> recorded("mine-$page")
                    url.queryParameterValues("language_not").isNotEmpty() -> recorded("rest-$page")
                    else -> recorded("all-$page")
                }
                else -> nothing(url)
            }
        }
    }
}
