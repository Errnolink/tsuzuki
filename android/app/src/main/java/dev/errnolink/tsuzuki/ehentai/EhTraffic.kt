package dev.errnolink.tsuzuki.ehentai

import android.app.Application
import eu.kanade.tachiyomi.util.system.connectivityManager
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Why nothing more is asked of E-Hentai. */
enum class EhStop {
    /** The site banned the reader's address. */
    BANNED,

    /** The account or address used up its images. */
    IMAGE_LIMIT,

    /** The site counted too many requests. */
    TOO_MANY,

    /** The site sent words where an image belongs. */
    REFUSED,

    /** An image failed as often as it may. */
    FAILED,
}

/** Whoever catches this must not ask again by itself. */
class EhStoppedException(val why: EhStop, message: String?, cause: Throwable? = null) : IOException(message, cause)

/** The stop behind an error, also when a network call wrapped it. */
fun Throwable.ehStop(): EhStop? =
    generateSequence(this) { it.cause }.take(8).filterIsInstance<EhStoppedException>().firstOrNull()?.why

/**
 * What the app knows of E-Hentai's patience. Both sites count one address, so all their sources share [shared].
 *
 * A ban is for one address, so it holds on the network it was met on. A pause lasts an hour at most, although a ban can
 * last longer: the address can change without the network, and one request an hour finds out.
 */
class EhTraffic(
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val activeNetwork: () -> Any? = { null },
) {
    private class Pause(val until: Long, val network: Any?)

    private val pauses = ConcurrentHashMap<EhStop, Pause>()
    private var nextStart = 0L

    /** The network requests go out on now, or null when there is none. */
    fun network(): Any? = activeNetwork()

    /** @param network where the pause holds, or null for every network. */
    fun pause(why: EhStop, millis: Long, network: Any? = null) {
        pauses[why] = Pause(now() + millis.coerceIn(0, LONGEST_PAUSE), network)
    }

    /** @param network the one the refused request went out on: by the time of the answer it can be another. */
    fun banned(text: String, network: Any?) = pause(EhStop.BANNED, EhWords.banLength(text) ?: LONGEST_PAUSE, network)

    fun resume(why: EhStop) {
        pauses.remove(why)
    }

    /** Minutes until the site may be asked again, rounded up, or null when it may be asked now. */
    fun minutesLeft(why: EhStop): Int? {
        val pause = pauses[why] ?: return null
        val left = pause.until - now()
        if (left <= 0) return null
        // Without a connection nothing tells that the reader moved
        if (pause.network != null && network().let { it != null && it != pause.network }) return null
        return ((left + 59_999) / 60_000).toInt()
    }

    /** What stands in the way of every request, not only of images. */
    fun closed(): EhStop? = listOf(EhStop.BANNED, EhStop.TOO_MANY).firstOrNull { minutesLeft(it) != null }

    /** Waits until [interval] has passed since the last request took its turn. */
    fun takeTurn(interval: Long, call: Call) {
        if (interval <= 0) return
        val start = synchronized(this) { maxOf(now(), nextStart).also { nextStart = it + interval } }
        while (true) {
            if (call.isCanceled()) throw IOException("Canceled")
            val left = start - now()
            if (left <= 0) return
            sleep(minOf(left, 100))
        }
    }

    companion object {
        const val LONGEST_PAUSE = 60 * 60_000L

        /** The limit comes back by a few images a minute. */
        const val LIMIT_PAUSE = 10 * 60_000L

        val shared = EhTraffic(activeNetwork = {
            // Some phones throw here for no reason of ours, and a request must not fail over it
            runCatching { Injekt.get<Application>().connectivityManager.activeNetwork }.getOrNull()
        })
    }
}

/** What the site says in plain words. */
internal object EhWords {
    private val BANNED =
        Regex("^(your|this) (ip( address)?|account) has been .{0,40}banned|^you have been .{0,40}banned", RegexOption.IGNORE_CASE)
    private val LIMIT = Regex("exceeded your image (viewing )?limits?", RegexOption.IGNORE_CASE)
    private val LIMIT_PAGE = Regex("^you have exceeded your image (viewing )?limits?", RegexOption.IGNORE_CASE)
    private val SPAN = Regex("(\\d+) (day|hour|minute|second)", RegexOption.IGNORE_CASE)

    /** The ban is a line of plain text, whatever the code. A gallery's title on a real page is never first. */
    fun isBan(text: String) = BANNED.containsMatchIn(text.take(200))

    fun isImageLimit(text: String) = LIMIT.containsMatchIn(text.take(1000))

    /** The limit as the whole answer, where a page of the site belongs. */
    fun isImageLimitPage(text: String) = LIMIT_PAGE.containsMatchIn(text.take(200))

    fun isImageLimit(url: HttpUrl) = url.encodedPath.endsWith("/509.gif") || url.encodedPath.endsWith("/509s.gif")

    /** How long the ban still lasts, when its text says so. */
    fun banLength(text: String): Long? = SPAN.findAll(text.substringAfter("expires in", "")).sumOf {
        it.groupValues[1].toLong().coerceAtMost(1000) * when (it.groupValues[2].lowercase()) {
            "day" -> 86_400_000L
            "hour" -> 3_600_000L
            "minute" -> 60_000L
            else -> 1000L
        }
    }.takeIf { it > 0 }
}

/** Retry-After in milliseconds, given in seconds or as a date. */
internal fun Response.askedToWait(now: Long): Long? {
    val value = header("Retry-After")?.trim() ?: return null
    return value.toLongOrNull()?.coerceIn(0, 365 * 86_400L)?.times(1000)
        ?: headers.getDate("Retry-After")?.let { (it.time - now).coerceAtLeast(0) }
}

/** Stands before every request to the site: keeps the chosen distance and lets nothing out while the site wants silence. */
class EhGuard(
    private val traffic: EhTraffic,
    private val interval: () -> Long,
    private val describe: (EhStop) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        if (!isSite(url)) return chain.proceed(chain.request())

        traffic.closed()?.let { throw EhStoppedException(it, describe(it)) }
        if (!isOriginalImage(url)) {
            traffic.takeTurn(interval(), chain.call())
            // The site may have closed while this request waited for its turn
            traffic.closed()?.let { throw EhStoppedException(it, describe(it)) }
        }

        val network = traffic.network()
        val response = chain.proceed(chain.request())
        val type = response.body.contentType()?.type
        if (type == null || type == "text") {
            val text = try {
                Jsoup.parse(response.peekBody(START).string()).text()
            } catch (e: Throwable) {
                response.close()
                throw e
            }
            if (EhWords.isBan(text)) {
                response.close()
                traffic.banned(text, network)
                throw EhStoppedException(EhStop.BANNED, describe(EhStop.BANNED))
            }
            if (EhWords.isImageLimitPage(text)) {
                response.close()
                traffic.pause(EhStop.IMAGE_LIMIT, EhTraffic.LIMIT_PAUSE)
                throw EhStoppedException(EhStop.IMAGE_LIMIT, describe(EhStop.IMAGE_LIMIT))
            }
        }
        if (response.code == 429 || response.code == 503) {
            response.askedToWait(now())?.takeIf { it > EhRetryPolicy.LONGEST_ASKED }?.let { traffic.pause(EhStop.TOO_MANY, it) }
        }
        return response
    }

    companion object {
        private const val START = 2048L
        private val HOSTS = setOf("e-hentai.org", "exhentai.org", "api.e-hentai.org")

        /** Pages and API of the site, not its thumbnails or image servers. */
        fun isSite(url: HttpUrl) = url.host in HOSTS || (url.host == "s.exhentai.org" && url.encodedPath == "/api.php")

        fun isOriginalImage(url: HttpUrl) = url.host in HOSTS && url.encodedPath.startsWith("/fullimg")
    }
}
