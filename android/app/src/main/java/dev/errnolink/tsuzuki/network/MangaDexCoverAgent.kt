package dev.errnolink.tsuzuki.network

import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import exh.md.utils.MdCoverVariantUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.IOException

/**
 * MangaDex answers a browser that asks for a cover with a page that checks for bots, and with status 200. Covers
 * therefore go out under the app's own name, and a page is never taken for a picture.
 */
object MangaDexCoverAgent : okhttp3.Interceptor {
    const val USER_AGENT = "Tsuzuki-Android"

    fun userAgentFor(url: String): String? = USER_AGENT.takeIf { MdCoverVariantUtil.isMangaDexCover(url) }

    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
        val request = chain.request()
        val agent = userAgentFor(request.url.toString()) ?: return chain.proceed(request)
        val response = chain.proceed(request.newBuilder().header("User-Agent", agent).build())
        if (response.isSuccessful && response.body.contentType()?.type == "text") {
            response.close()
            throw IOException("MangaDex sent a page instead of a cover")
        }
        return response
    }
}

/** The client every picture is loaded with that has no source of its own. */
fun OkHttpClient.forPictures(): OkHttpClient = newBuilder().addInterceptor(MangaDexCoverAgent).build()

/** Earlier versions kept that page in the picture cache. A stored cover that is no picture is dropped and asked for again, once. */
class StoredCoverRepair(private val cache: () -> DiskCache?) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val result = chain.proceed()
        val url = chain.request.data as? String
        if (result !is ErrorResult || url == null || !MdCoverVariantUtil.isMangaDexCover(url)) return result
        val dropped = withContext(Dispatchers.IO) { cache()?.remove(chain.request.diskCacheKey ?: url) == true }
        return if (dropped) chain.proceed() else result
    }
}
