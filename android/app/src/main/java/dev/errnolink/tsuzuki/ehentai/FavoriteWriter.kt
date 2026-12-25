package dev.errnolink.tsuzuki.ehentai

import eu.kanade.tachiyomi.network.await
import exh.favorites.FavoritesSyncStatus.SyncError
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import tachiyomi.core.common.util.lang.withIOContext
import java.io.IOException
import kotlin.random.Random

/**
 * Sends the writes of one favorites sync to E-Hentai without wearing out the reader's welcome there.
 *
 * Only a lost connection, 429 and 5xx are tried again, at most [ATTEMPTS] times with growing waits. A request may go out
 * again although its answer was lost, because both writes of the sync name an end state: "this gallery is in folder n"
 * and "these galleries are in no folder". A new kind of write must be checked for that before it comes through here.
 */
class FavoriteWriter(
    client: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: Random = Random,
    private val onNetworkError: (IOException) -> Unit = {},
) {
    /** The site wants no more of this sync. */
    class Stopped(val reason: SyncError) : Exception(reason.toString())

    // OkHttp repeats a 503 with "Retry-After: 0" by itself, without a wait
    private val client = client.newBuilder()
        .addNetworkInterceptor { chain ->
            val answer = chain.proceed(chain.request())
            if (answer.code == 503 && answer.header("Retry-After")?.trim()?.toLongOrNull() == 0L) {
                answer.newBuilder().removeHeader("Retry-After").build()
            } else {
                answer
            }
        }
        .build()

    /** The site asked for silence until then, also for the next write. */
    private var quietUntil = 0L

    /** True when the site took the write, false when it failed [ATTEMPTS] times. Throws [Stopped] to end the sync. */
    suspend fun send(request: Request): Boolean {
        val once = request.newBuilder().method(request.method, request.body?.let(::SentOnce)).build()
        repeat(ATTEMPTS) { attempt ->
            (quietUntil - now()).takeIf { it > 0 }?.let { delay(it) }

            val answer = try {
                // Closed here, also when reading it fails or the sync is cancelled
                withIOContext { client.newCall(once).await().use(::read) }
            } catch (e: IOException) {
                // The site closed before this write could go out
                when (e.ehStop()) {
                    EhStop.BANNED -> throw Stopped(SyncError.Banned)
                    EhStop.TOO_MANY -> throw Stopped(SyncError.AskedToWait(EhTraffic.shared.minutesLeft(EhStop.TOO_MANY)))
                    EhStop.IMAGE_LIMIT -> throw Stopped(SyncError.ImageLimit)
                    else -> Unit
                }
                onNetworkError(e)
                Answer.TryAgain(asked = null, tooMany = false)
            }

            when (answer) {
                Answer.Done -> return true
                is Answer.Stop -> throw Stopped(answer.reason)
                is Answer.TryAgain -> {
                    val asked = answer.asked ?: 0
                    if (asked > LONGEST_WAIT) throw Stopped(SyncError.AskedToWait(minutes(asked)))
                    when {
                        attempt < ATTEMPTS - 1 ->
                            delay(maxOf(asked, WAITS[attempt]) + random.nextLong(WAITS[attempt] / 4))
                        answer.tooMany -> throw Stopped(SyncError.AskedToWait(minutes = null))
                        else -> quietUntil = now() + asked
                    }
                }
            }
        }
        return false
    }

    private fun read(response: Response): Answer {
        val page = response.peekBody(PAGE_START).string()
        val text by lazy { Jsoup.parse(page) }

        return when {
            EhWords.isBan(text.text()) -> Answer.Stop(SyncError.Banned)
            EhWords.isImageLimitPage(text.text()) -> Answer.Stop(SyncError.ImageLimit)
            response.code == 429 || response.code >= 500 ->
                Answer.TryAgain(response.askedToWait(now()), tooMany = response.code == 429)
            !response.isSuccessful -> Answer.Stop(SyncError.Refused(response.code))
            // ExHentai answers a stranger with nothing, or with the sad panda
            page.isBlank() || response.body.contentType()?.type == "image" ||
                response.request.url.host == "forums.e-hentai.org" ||
                response.request.url.encodedPath == "/bounce_login.php" ||
                text.text().startsWith("This page requires you to log on", ignoreCase = true) ||
                text.selectFirst("input[name=PassWord]") != null -> Answer.Stop(SyncError.NotLoggedInSyncError)
            !isFavoritesAnswer(text) -> Answer.Stop(SyncError.Unexpected(text.text().take(160)))
            else -> Answer.Done
        }
    }

    /**
     * "Add" answers with a little page that updates the window it came from and closes itself, "remove" with the
     * favorites page. Any mark of either counts, so that a small change on the site does not stop every sync.
     */
    private fun isFavoritesAnswer(page: Document): Boolean =
        page.selectFirst(".fp, #favform, #galpop, [name=favcat], [name=ddact], form[action*=favorites.php]") != null ||
            page.select("script").any { "window.close" in it.data() || "window.opener" in it.data() }

    private fun minutes(millis: Long) = ((millis + 59_999) / 60_000).toInt()

    private sealed interface Answer {
        data object Done : Answer
        class Stop(val reason: SyncError) : Answer
        class TryAgain(val asked: Long?, val tooMany: Boolean) : Answer
    }

    /** Keeps OkHttp from sending a write again on its own once it has begun to go out. */
    private class SentOnce(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private companion object {
        const val ATTEMPTS = 3
        const val LONGEST_WAIT = 60_000L
        const val PAGE_START = 256L * 1024
        val WAITS = longArrayOf(2_000, 6_000)
    }
}
