package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import org.jsoup.Jsoup
import tachiyomi.core.common.util.lang.withIOContext
import java.io.IOException
import java.util.WeakHashMap

/**
 * Fetches page images and asks again when one fails, each time at a fresh address.
 *
 * A page has [EhRetryPolicy.RETRIES] new tries in all. A caller that soon comes back with it, because the image broke off
 * after this returned, uses one of them, so the retries of a download do not multiply with these. After they are used up
 * the next call starts anew: that is the reader's own tap.
 */
class EhImages(
    private val traffic: EhTraffic,
    private val describe: (EhStop) -> String?,
    /** What to say when a gallery is left alone for that many minutes. */
    private val describeGallery: (Int) -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Tries(var used: Int = 0, var tooMany: Boolean = false, var last: Long = 0)

    private val tries = WeakHashMap<Page, Tries>()

    private class Refusals(var inARow: Int = 0, var until: Long = 0)

    private val refusals = object : LinkedHashMap<String, Refusals>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Refusals>) = size > GALLERIES
    }

    /** Throws when the image limit is used up or the gallery is left alone, before anything is asked. */
    fun check(url: String) {
        if (traffic.minutesLeft(EhStop.IMAGE_LIMIT) != null) stop(EhStop.IMAGE_LIMIT)
        val left = synchronized(refusals) { refusals[gallery(url)]?.until ?: 0 } - now()
        if (left > 0) throw EhStoppedException(EhStop.REFUSED, describeGallery(((left + 59_999) / 60_000).toInt()))
    }

    /**
     * The site sent words the app does not know where an image or its page belongs. That page has failed. A second time
     * in a row means that the site has something against more requests, so the gallery is left alone for a while.
     */
    fun refused(url: String, text: String): Nothing {
        synchronized(refusals) {
            gallery(url)?.let { refusals.getOrPut(it, ::Refusals) }?.run {
                if (++inARow >= REFUSALS) {
                    inARow = 0
                    until = now() + GALLERY_PAUSE
                }
            }
        }
        val words = text.take(160).takeIf { said -> said.none { it == '\uFFFD' || it.isISOControl() } }
        throw EhStoppedException(EhStop.REFUSED, listOfNotNull(describe(EhStop.REFUSED), words?.ifBlank { null }).joinToString(" "))
    }

    private fun gallery(url: String) = GALLERY.find(url)?.run { groupValues[1].ifEmpty { groupValues[2] } }

    /** The site showed its "509" picture in place of the page. */
    fun limitReached(): Nothing {
        traffic.pause(EhStop.IMAGE_LIMIT, EhTraffic.LIMIT_PAUSE)
        stop(EhStop.IMAGE_LIMIT)
    }

    /**
     * @param fetch asks for the image at an address and hands back any answer.
     * @param refresh finds a new address for the page.
     */
    suspend fun load(page: Page, fetch: suspend (String) -> Response, refresh: suspend () -> String): Response {
        var url = page.imageUrl!!
        val mine = synchronized(tries) {
            val before = tries[page]?.takeIf { now() - it.last < SAME_ATTEMPT }
            if (before != null) before.apply { used++ } else Tries().also { tries[page] = it }
        }
        if (mine.used > EhRetryPolicy.RETRIES) giveUp(page, IOException("The image broke off"))
        var stale = false
        while (true) {
            check(page.url)
            mine.last = now()
            val original = EhGuard.isOriginalImage(url.toHttpUrl())
            var error: Exception
            val problem = try {
                // An original is asked for at its own address again: a fresh one could only be a smaller image
                if (stale && !original) url = refresh()
                stale = false
                val network = traffic.network()
                val response = fetch(url)
                val code = response.code
                judge(page, response, network) ?: return response
                error = HttpException(code)
                EhProblem.Status(code, response.askedToWait(now()))
            } catch (e: IOException) {
                if (e.ehStop() != null) throw e
                error = e
                EhProblem.LostConnection
            } catch (e: HttpException) {
                // From the page that holds the address
                error = e
                if (e.code < 500) giveUp(page, e)
                EhProblem.Status(e.code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                giveUp(page, e)
            }
            val wait = EhRetryPolicy.wait(problem, mine.used, mine.tooMany, sameAddress = original) ?: giveUp(page, error)
            mine.used++
            if (problem is EhProblem.Status && problem.code == 429) mine.tooMany = true
            stale = true
            delay(wait)
        }
    }

    /** Null for an image. Closes everything else, and ends the page when more tries cannot help. */
    private suspend fun judge(page: Page, response: Response, network: Any?): Unit? {
        if (EhWords.isImageLimit(response.request.url) || response.code == 509) {
            response.close()
            limitReached()
        }
        val text = try {
            // What it is called does not count: a warning can come as "image/jpeg", and only its first bytes tell
            withIOContext {
                if (response.isSuccessful) {
                    val start = response.peekBody(EhImageStart.LENGTH).bytes()
                    if (start.isEmpty()) throw IOException("The image broke off")
                    if (EhImageStart.isImage(start)) return@withIOContext null
                }
                val type = response.body.contentType()?.type
                if (response.isSuccessful || type == null || type == "text") Jsoup.parse(response.peekBody(START).string()).text() else ""
            }
        } catch (e: Throwable) {
            response.close()
            throw e
        }
        if (text == null) {
            synchronized(refusals) { gallery(page.url)?.let(refusals::remove) }
            return null
        }
        response.close()
        if (EhWords.isBan(text)) {
            traffic.banned(text, network)
            stop(EhStop.BANNED)
        }
        if (EhWords.isImageLimit(text)) limitReached()
        if (response.isSuccessful) refused(page.url, text)
        return Unit
    }

    private fun giveUp(page: Page, error: Exception): Nothing {
        synchronized(tries) { tries.remove(page) }
        throw EhStoppedException(EhStop.FAILED, error.message, error)
    }

    private fun stop(why: EhStop): Nothing = throw EhStoppedException(why, describe(why))

    private companion object {
        const val START = 8192L

        /** Longer than the downloader waits between its tries. */
        const val SAME_ATTEMPT = 30_000L

        const val REFUSALS = 2
        const val GALLERY_PAUSE = 10 * 60_000L
        const val GALLERIES = 50

        /** The gallery's number in the address of an image's page or of a thumbnail page. */
        val GALLERY = Regex("/s/[^/?]+/(\\d+)-|/g/(\\d+)/")
    }
}
