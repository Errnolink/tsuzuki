package exh.favorites

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Answers every request from memory and counts the answers that were never closed. */
internal class FakeEhSite(private val now: () -> Long = { 0 }) : Interceptor {
    class Seen(val request: Request, val at: Long)

    val seen = CopyOnWriteArrayList<Seen>()
    val times get() = seen.map { it.at }
    val open = AtomicInteger()

    /** What the site does with request number n, counted from 1. */
    var answer: Visit.(n: Int) -> Response = { page(DONE) }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        seen += Seen(chain.request(), now())
        return Visit(chain).answer(seen.size)
    }

    inner class Visit(private val chain: Interceptor.Chain) {
        val request get() = chain.request()
        val isCanceled get() = chain.call().isCanceled()

        fun page(
            body: String,
            code: Int = 200,
            retryAfter: String? = null,
            type: String = "text/html",
            cookies: List<String> = emptyList(),
        ): Response {
            open.incrementAndGet()
            val source = object : ForwardingSource(Buffer().writeUtf8(body)) {
                private var closed = false
                override fun close() {
                    if (!closed) open.decrementAndGet()
                    closed = true
                    super.close()
                }
            }
            val answer: ResponseBody = source.buffer().asResponseBody(type.toMediaType(), body.length.toLong())
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .apply { retryAfter?.let { header("Retry-After", it) } }
                .apply { cookies.forEach { addHeader("Set-Cookie", it) } }
                .body(answer).build()
        }
    }

    companion object {
        const val DONE = "<html><body><script>window.close();</script><p>Updated</p></body></html>"
        const val BANNED = "Your IP address has been temporarily banned for excessive pageloads which indicates that " +
            "you are using automated mirroring/harvesting software. The ban expires in 59 minutes and 48 seconds"
        const val LOGIN = "<html><body><p>This page requires you to log on.</p></body></html>"
    }
}
