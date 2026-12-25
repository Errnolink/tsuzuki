package dev.errnolink.tsuzuki.ehentai

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/** Where the login may go: the two sites and their subdomains. Images come from the machines of strangers. */
object EhLoginCookies {
    private val SITES = listOf("e-hentai.org", "exhentai.org")

    fun belongTo(url: HttpUrl) = SITES.any { url.host == it || url.host.endsWith(".$it") }

    /** For a client whose requests carry the login from the start. As a network interceptor it also sees every redirect. */
    val guard = Interceptor { chain ->
        val request = chain.request()
        val allowed = belongTo(request.url)
        chain.proceed(if (allowed) request else request.newBuilder().removeHeader("Cookie").build())
    }
}
