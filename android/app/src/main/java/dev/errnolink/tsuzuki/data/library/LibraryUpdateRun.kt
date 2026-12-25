package dev.errnolink.tsuzuki.data.library

import dev.errnolink.tsuzuki.data.SmartUpdate
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.minutes

/** Some children committed chapters before another source failed. They won't be new on retry. */
internal class PartialMergeUpdate(val chapters: List<Chapter>, cause: Exception) : Exception(cause.message, cause)

/** One title gets this long. A dead connection ends sooner, by the limits of the http client. */
private val TitlePatience = 3.minutes

/** After this many titles in a row without an answer a source is not asked for the rest of its titles. */
private const val SilentTitles = 8

/** One run owns the shared notification builder and the badge's read-modify-write sequence. */
internal class LibraryUpdateRun(
    private val total: Int,
    private val smartUpdate: SmartUpdate?,
    private val showProgress: suspend (List<Manga>, Int, Int) -> Unit,
    private val addNewChapters: (Int) -> Unit,
    private val onError: suspend (Manga, Throwable) -> Unit,
    private val stillInLibrary: suspend (Long) -> Boolean,
    private val onFound: (Manga, Int) -> Unit = { _, _ -> },
) {
    private val lock = Mutex()
    private val active = mutableListOf<Manga>()
    private var completed = 0
    private val updates = mutableListOf<Pair<Manga, Array<Chapter>>>()

    /** By source, the titles in a row that got no answer. */
    private val silent = mutableMapOf<Long, Int>()
    val newUpdates: List<Pair<Manga, Array<Chapter>>> get() = updates
    var failedCount = 0
        private set

    suspend fun skip() = lock.withLock {
        showProgress(active, ++completed, total)
    }

    suspend fun update(manga: Manga, fetch: suspend () -> List<Chapter>) {
        // A queued snapshot may be minutes old by the time its source gets a slot.
        if (!stillInLibrary(manga.id)) {
            skip()
            return
        }
        val givenUp = lock.withLock {
            active.add(manga)
            showProgress(active, completed, total)
            (silent[manga.source] ?: 0) >= SilentTitles
        }

        var failed = false
        var unanswered = false
        val chapters = try {
            if (givenUp) throw SocketTimeoutException("timeout")
            val result = answer(fetch)
            currentCoroutineContext().ensureActive()
            smartUpdate?.markChecked(manga.id)
            result
        } catch (e: Throwable) {
            // Goes on only while the run itself is wanted. A cancel or an Error that comes out of a source is that
            // title's failure; passed on, it would end the run for every other source, and without a word.
            currentCoroutineContext().ensureActive()
            failed = true
            smartUpdate?.markFailed(manga.id)
            val error = if (e is CancellationException) SocketTimeoutException("timeout") else e
            unanswered = error is InterruptedIOException
            onError(manga, if (error is PartialMergeUpdate) error.cause ?: error else error)
            if (error is PartialMergeUpdate) error.chapters else emptyList()
        }

        lock.withLock {
            if (failed) failedCount++
            // The sources behind merged titles differ from title to title.
            if (!unanswered) silent.remove(manga.source) else if (manga.source != MERGED_SOURCE_ID) silent.merge(manga.source, 1, Int::plus)
            if (chapters.isNotEmpty()) {
                addNewChapters(chapters.size)
                updates.add(manga to chapters.toTypedArray())
                onFound(manga, chapters.size)
            }
            active.remove(manga)
            showProgress(active, ++completed, total)
        }
    }

    /** Source code may block its thread and never hear a cancel. So it runs on its own, and is only waited for. */
    private suspend fun answer(fetch: suspend () -> List<Chapter>): List<Chapter> {
        val own = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        val work = own.async { fetch() }
        try {
            return withTimeoutOrNull(TitlePatience) { work.await() } ?: throw SocketTimeoutException("timeout")
        } finally {
            own.cancel()
        }
    }
}
