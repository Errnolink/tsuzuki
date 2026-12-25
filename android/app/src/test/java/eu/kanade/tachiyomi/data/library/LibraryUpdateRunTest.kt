package eu.kanade.tachiyomi.data.library

import dev.errnolink.tsuzuki.data.DetailsFreshness
import dev.errnolink.tsuzuki.data.SmartUpdate
import dev.errnolink.tsuzuki.data.library.LibraryUpdateRun
import dev.errnolink.tsuzuki.data.library.PartialMergeUpdate
import dev.errnolink.tsuzuki.data.library.queueMergedDownloads
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.seconds

class LibraryUpdateRunTest {
    private val merged = Manga.create().copy(id = 10, source = MERGED_SOURCE_ID)
    private val other = Manga.create().copy(id = 11, source = 123)
    private val checks = mutableMapOf<Long, Long>()
    private val smart = SmartUpdate(object : DetailsFreshness.Store {
        override fun get(mangaId: Long) = checks[mangaId] ?: 0L
        override fun put(mangaId: Long, at: Long) {
            checks[mangaId] = at
        }
    })
    private val failures = mutableListOf<Long>()
    private val progress = mutableListOf<Pair<Int, Int>>()
    private var badge = 0
    private val removed = mutableSetOf<Long>()
    private val run = LibraryUpdateRun(
        total = 2,
        stillInLibrary = { it !in removed },
        smartUpdate = smart,
        showProgress = { active, completed, _ ->
            // A slow first notification must not overwrite a later one with stale progress.
            if (completed == 1) yield()
            progress.add(completed to active.size)
        },
        addNewChapters = { badge += it },
        onError = { manga, _ -> failures.add(manga.id) },
    )

    @Test
    fun `a favorite removed while queued consumes a slot without fetching or starting cooldown`() = runTest {
        // Only the database says whether a title is still in the library; the snapshot flag is not read.
        val queued = other
        run.update(merged) {
            removed.add(queued.id)
            emptyList()
        }
        var fetched = false
        run.update(queued) { fetched = true; emptyList() }
        assertFalse(fetched)
        assertFalse(queued.id in checks)
        assertEquals(2 to 0, progress.last())
        assertEquals(0, run.failedCount)
    }

    @Test
    fun `a failed merge retries before a successful empty check is repeated`() = runTest {
        run.update(merged) { throw IOException("offline") }
        run.update(other) { emptyList() }

        val checkedAt = checks.getValue(other.id)
        assertFalse(smart.isDue(SmartUpdate.Title(merged.id, 0), checkedAt))
        val retry = checkedAt + SmartUpdate.RUN_EVERY_HOURS * 3_600_000L
        assertTrue(smart.isDue(SmartUpdate.Title(merged.id, 0), retry))
        assertFalse(smart.isDue(SmartUpdate.Title(other.id, 0), retry))
        assertEquals(listOf(merged.id), failures)
        assertEquals(1, run.failedCount)
    }

    @Test
    fun `successful child updates still notify when a sibling fails and the merge remains due`() = runTest {
        val chapter = Chapter.create().copy(id = 7, mangaId = 42)
        run.update(merged) { throw PartialMergeUpdate(listOf(chapter), IOException("offline")) }
        assertEquals(chapter, run.newUpdates.single().second.single())
        assertEquals(listOf(merged.id), failures)
        assertEquals(1, run.failedCount)
        assertTrue(smart.isDue(SmartUpdate.Title(merged.id, 0), System.currentTimeMillis() + SmartUpdate.DAY))
    }

    @Test
    fun `cancelling a fetch neither reports a title failure nor starts its cooldown`() = runTest {
        val job = launch { run.update(merged) { awaitCancellation() } }
        yield()
        yield()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(failures.isEmpty())
        assertTrue(checks.isEmpty())
    }

    @Test
    fun `a source that cancels itself or breaks is one missed title and not the end of the run`() = runTest {
        coroutineScope {
            launch { run.update(merged) { throw CancellationException("a time limit of its own") } }
            launch { run.update(other) { yield(); throw NoSuchMethodError("built for another app") } }
        }
        assertEquals(listOf(merged.id, other.id), failures.sorted())
        assertEquals(2 to 0, progress.last())
        assertEquals(2, run.failedCount)
    }

    @Test
    fun `a source that never answers and hears no cancel is given up, and the run ends`() = runTest(timeout = 10.seconds) {
        val never = CompletableDeferred<List<Chapter>>()
        try {
            coroutineScope {
                launch { run.update(merged) { withContext(NonCancellable) { never.await() } } }
                launch { run.update(other) { emptyList() } }
            }
            assertEquals(listOf(merged.id), failures)
            assertEquals(2 to 0, progress.last())
        } finally {
            never.complete(emptyList())
        }
    }

    @Test
    fun `a source that stays silent is not asked for every title it has`() = runTest {
        var asked = 0
        fun title(id: Long, source: Long) = Manga.create().copy(id = id, source = source)
        repeat(30) { run.update(title(it.toLong(), 5)) { asked++; throw SocketTimeoutException("timeout") } }
        assertEquals(8, asked)
        assertEquals(30, run.failedCount)
        run.update(title(40, 6)) { asked++; emptyList() }
        assertEquals(9, asked, "the others are asked as always")
        assertEquals(30, run.failedCount)
    }

    @Test
    fun `an answer in between keeps a slow source in the run`() = runTest {
        var asked = 0
        repeat(30) { n ->
            run.update(Manga.create().copy(id = n.toLong(), source = 5)) {
                asked++
                if (n % 6 == 5) emptyList() else throw SocketTimeoutException("timeout")
            }
        }
        assertEquals(30, asked)
    }

    @Test
    fun `overlapping title completions cannot rewind progress or drop chapters`() = runTest {
        coroutineScope {
            launch { run.update(merged) { yield(); listOf(Chapter.create().copy(id = 1)) } }
            launch { run.update(other) { yield(); listOf(Chapter.create().copy(id = 2), Chapter.create().copy(id = 3)) } }
        }

        assertEquals(listOf(0 to 1, 0 to 2, 1 to 1, 2 to 0), progress)
        assertEquals(3, badge)
        assertEquals(listOf(1L, 2L, 3L), run.newUpdates.flatMap { it.second.map(Chapter::id) })
    }

    @Test
    fun `a title removed while queued still completes its progress slot`() = runTest {
        run.update(merged) { emptyList() }
        run.skip()
        assertEquals(2 to 0, progress.last())
        assertEquals(setOf(merged.id), checks.keys)
    }

    @Test
    fun `a disabled merge child cannot start downloads and enabled chapters keep their owner`() = runTest {
        val enabled = Manga.create().copy(id = 42, source = 100)
        val a = Chapter.create().copy(id = 1, mangaId = enabled.id, url = "/same")
        val b = a.copy(id = 2, mangaId = 43)
        val queued = mutableListOf<Pair<Long, Long>>()
        suspend fun queue(chapters: List<Chapter>) = queueMergedDownloads(listOf(enabled), chapters) { manga, batch ->
            batch.forEach { queued.add(manga.id to it.id) }
        }

        assertFalse(queue(listOf(b)))
        assertTrue(queue(listOf(a, b)))
        assertEquals(listOf(42L to 1L), queued)
    }
}
