package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.data.track.TrackerTrouble
import exh.md.handlers.AutoTrackResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/** How far a run got. It is kept until the run is finished, so that a stop or a restart of the phone loses nothing. */
@Serializable
data class AutoTrackProgress(
    /** The last title each service is done with. Titles go by their ids. */
    val cursors: Map<String, Long> = emptyMap(),
    /** Where a service, or [MANGADEX], gave no answer. */
    val stops: Map<String, Stop> = emptyMap(),
    /** How often a title failed for a service, by [key]. */
    val failures: Map<String, Int> = emptyMap(),
    val linked: Map<String, Int> = emptyMap(),
    val alreadyLinked: Int = 0,
    val noLink: Int = 0,
    val skippedByRating: Int = 0,
    /** The last title in the three numbers above, so that a second visit does not count again. */
    val counted: Long = 0,
    val done: Int = 0,
) {
    @Serializable
    data class Stop(val mangaId: Long, val times: Int)

    fun failures(mangaId: Long, service: String) = failures[key(mangaId, service)] ?: 0

    /** [services] are done with this title, for better or worse. */
    fun past(mangaId: Long, services: Collection<String>) =
        copy(cursors = cursors + services.associateWith { maxOf(mangaId, cursors[it] ?: 0) }, stops = stops - services.toSet())

    fun settled(mangaId: Long, services: Collection<String>) =
        past(mangaId, services).run { copy(failures = failures - services.map { key(mangaId, it) }.toSet()) }

    fun failed(mangaId: Long, services: Collection<String>) = past(mangaId, services).run {
        copy(failures = failures + services.associate { key(mangaId, it) to failures(mangaId, it) + 1 })
    }

    /** The reader signed in to [services] just now. */
    fun anew(services: Set<String>) = copy(
        cursors = cursors - services,
        stops = stops - services,
        failures = failures.filterKeys { it.substringAfter('|') !in services },
    )

    companion object {
        const val MANGADEX = "md"

        fun key(mangaId: Long, service: String) = "$mangaId|$service"
    }
}

/** One go of a run over the library for "Link MangaDex titles automatically". [AutoTrackBackfillJob] gives it the app's own parts. */
class AutoTrackBackfill(
    private val state: AutoTrackState,
    private val services: () -> Set<String>,
    private val candidates: suspend (Set<String>) -> List<AutoTrackCandidate>,
    private val bind: suspend (Long, Set<String>) -> AutoTrackResult,
    private val onStart: suspend () -> Unit = {},
    /** Every now and then, with true when something was linked since the last time. */
    private val onBatch: suspend (Boolean) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** After [Later] the run goes on where it is, in a new go. */
    enum class End { Finished, Later }

    var done = 0
        private set
    var total = 0
        private set

    private var progress = AutoTrackProgress()
    private var linkedAny = false

    /** The services that answer nobody for now, or want a new sign-in. This go leaves them alone. */
    private val out = mutableMapOf<String, TrackerTrouble>()

    suspend fun run(): End {
        if (services().isEmpty()) return End.Finished
        progress = state.progress()
        val again = progress.failures.toMutableMap()
        onStart()
        while (true) {
            state.takeSignedIn().let { new ->
                out -= new
                progress = progress.anew(new)
                state.setProgress(progress)
            }
            val services = services()
            val candidates = candidates(services)
            val todo = todo(candidates, again)
            logcat(LogPriority.INFO) { "Auto-track backfill: ${todo.size} of ${candidates.size} candidates, services ${services.sorted()}" }
            done = progress.done
            total = done + todo.size
            var batch = 0
            for (title in todo) {
                // A tracker came or went. The new one needs the titles before this one too.
                if (services() != services) break
                if (!visit(title)) {
                    batchDone()
                    return End.Later
                }
                title.services.forEach { again -= AutoTrackProgress.key(title.mangaId, it) }
                done++
                progress = progress.copy(done = done)
                state.setProgress(progress)
                if (++batch % BATCH_SIZE == 0) batchDone()
            }
            if (batch % BATCH_SIZE != 0) batchDone()
            if (services() != services) continue
            val tryAgain = out.values.any { it != TrackerTrouble.SignIn } || progress.failures.values.any { it < MOST_TRIES }
            if (tryAgain) return End.Later
            finish(candidates)
            return End.Finished
        }
    }

    /** What is still open, with [again] for a second or third try. */
    private fun todo(candidates: List<AutoTrackCandidate>, again: Map<String, Int>): List<AutoTrackCandidate> {
        val pairs = candidates.flatMap { title -> title.services.map { AutoTrackProgress.key(title.mangaId, it) } }.toSet()
        // A title that was removed or linked by hand meanwhile is no failure any more
        progress = progress.copy(failures = progress.failures.filterKeys { it in pairs })
        return candidates.mapNotNull { title ->
            val open = title.services.filter { service ->
                service !in out && (
                    title.mangaId > (progress.cursors[service] ?: 0) ||
                        (again[AutoTrackProgress.key(title.mangaId, service)] ?: MOST_TRIES) < MOST_TRIES
                    )
            }
            if (open.isEmpty()) null else AutoTrackCandidate(title.mangaId, open.toSet())
            // New titles first: a second try during an outage would only use up the tries of the first few titles
        }.sortedBy { title -> title.services.all { AutoTrackProgress.key(title.mangaId, it) in again } }
    }

    private suspend fun batchDone() = onBatch(linkedAny).also { linkedAny = false }

    private fun finish(candidates: List<AutoTrackCandidate>) {
        val unchecked = candidates.count { title ->
            title.services.any { progress.failures(title.mangaId, it) > 0 || it in out && title.mangaId > (progress.cursors[it] ?: 0) }
        }
        // A sync or a restore starts a run too, and most of those find nothing to do. They have no news.
        if (progress.done > 0 || unchecked > 0 || state.summary().isBlank()) {
            state.setSummary(
                buildSummary(progress.linked, progress.alreadyLinked, progress.noLink, progress.skippedByRating, unchecked),
            )
        }
        state.clearProgress()
    }

    /** False when MangaDex cannot be reached: then no other title has a chance either. */
    private suspend fun visit(title: AutoTrackCandidate): Boolean {
        var open = title.services - out.keys
        var waits = 0
        while (open.isNotEmpty()) {
            val result = try {
                bind(title.mangaId, open)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Auto-track backfill failed for ${title.mangaId}" }
                AutoTrackResult.Failed(open.associateWith { TrackerTrouble.Title })
            }
            count(title.mangaId, result)
            progress = progress.settled(title.mangaId, open - result.failed.keys)
            val busy = if (waits < MOST_WAITS) result.failed.filterValues { it == TrackerTrouble.Busy }.keys else emptySet()
            val failed = result.failed - busy
            if (result is AutoTrackResult.Failed && result.mangaDex) {
                if (busy.isEmpty() && !failed(title.mangaId, AutoTrackProgress.MANGADEX, failed.keys, failed.values.first())) return false
            } else {
                failed.forEach { (service, trouble) -> failed(title.mangaId, service, setOf(service), trouble) }
            }
            state.setProgress(progress)
            if (busy.isEmpty()) return true
            open = busy
            waits++
            delay(BUSY_WAIT_MS)
        }
        return true
    }

    /** Writes a failure down. False when [site] itself is the trouble. */
    private fun failed(mangaId: Long, site: String, services: Set<String>, trouble: TrackerTrouble): Boolean {
        when {
            trouble == TrackerTrouble.Title -> progress = progress.failed(mangaId, services)
            trouble == TrackerTrouble.SignIn && site != AutoTrackProgress.MANGADEX -> {
                out[site] = trouble
                return false
            }
            else -> {
                val times = progress.stops[site]?.takeIf { it.mangaId == mangaId }?.times ?: 0
                if (times + 1 < MOST_TRIES) {
                    progress = progress.copy(stops = progress.stops + (site to AutoTrackProgress.Stop(mangaId, times + 1)))
                    state.setProgress(progress)
                    if (site != AutoTrackProgress.MANGADEX) out[site] = trouble
                    return false
                }
                // It is this title that gets no answer. The next one shows whether the site is there.
                progress = progress.failed(mangaId, services).run { copy(stops = stops - site) }
            }
        }
        return true
    }

    private fun count(mangaId: Long, result: AutoTrackResult) {
        if (result is AutoTrackResult.Linked) {
            linkedAny = linkedAny || result.services.isNotEmpty()
            result.services.forEach { service ->
                progress = progress.copy(linked = progress.linked + (service to (progress.linked[service] ?: 0) + 1))
            }
        }
        val noLink = when (result) {
            is AutoTrackResult.Linked -> result.noLink
            is AutoTrackResult.NoLink -> result.services
            else -> emptySet()
        }
        state.cacheNoLink(mangaId, noLink, now())
        if (mangaId <= progress.counted) return
        val counted = when (result) {
            is AutoTrackResult.Linked ->
                if (result.services.isEmpty() && result.noLink.isEmpty() && result.failed.isEmpty()) {
                    progress.copy(alreadyLinked = progress.alreadyLinked + 1)
                } else {
                    return
                }
            is AutoTrackResult.NoLink -> progress.copy(noLink = progress.noLink + 1)
            AutoTrackResult.SkippedByRating -> progress.copy(skippedByRating = progress.skippedByRating + 1)
            AutoTrackResult.NotMangaDex, is AutoTrackResult.Failed -> return
        }
        progress = counted.copy(counted = mangaId)
    }

    private companion object {
        const val BATCH_SIZE = 50
        const val MOST_TRIES = 3
        const val MOST_WAITS = 3
        const val BUSY_WAIT_MS = 60_000L
    }
}
