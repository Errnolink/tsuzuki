package dev.errnolink.tsuzuki.ui.details

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.ui.manga.track.TrackItem
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack

/** What the tracking menu changes. */
internal enum class TrackField { Status, Chapter, Score, Started, Finished }

/** Where the tracking menu is. */
internal sealed interface TrackingPage {
    data object Trackers : TrackingPage
    data class One(val trackerId: Long) : TrackingPage
    data class Date(val trackerId: Long, val start: Boolean) : TrackingPage
}

/** [shown] is the entry as it looks at once, [send] is the tracker's own way to save it. */
private class TrackChange(val shown: (Track) -> Track, val send: suspend (Tracker, DbTrack) -> Unit)

/**
 * The trackers of one title while their menu is open. A change shows at once and is saved after a short
 * rest, so ten presses on plus are one save. The saves of a title go one after the other, and each starts
 * from the entry as it is stored then. What a tracker does not take goes back to the stored value.
 */
@Stable
internal class TrackingMenuState(
    private val mangaId: Long,
    private val getTracks: GetTracks = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val refreshTracks: RefreshTracks = Injekt.get(),
    /** Lives on when the page is left, so that the last change is still saved. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private data class Key(val trackerId: Long, val field: TrackField)

    var loading by mutableStateOf(true)
        private set
    private var stored by mutableStateOf(emptyList<TrackItem>())
    private val changes = mutableStateMapOf<Key, TrackChange>()
    private val waiting = mutableMapOf<Key, Job>()
    private val saving = Mutex()

    /** Trackers whose last change was not saved. */
    private val failed = mutableStateMapOf<Long, Boolean>()

    var page by mutableStateOf<TrackingPage?>(null)
    private var open = false

    /** The linked trackers with the changes that are not saved yet. */
    val linked: List<TrackItem>
        get() = trackingPanelRows(stored).map { item ->
            val track = changes.entries.filter { it.key.trackerId == item.tracker.id }.fold(item.track!!) { track, change -> change.value.shown(track) }
            item.copy(track = track)
        }

    fun notSaved(trackerId: Long): Boolean = failed[trackerId] == true

    /** One tracker needs no list before it. */
    fun current(linked: List<TrackItem>): TrackingPage {
        val asked = page
        val id = (asked as? TrackingPage.One)?.trackerId ?: (asked as? TrackingPage.Date)?.trackerId
        return when {
            id != null && linked.any { it.tracker.id == id } -> asked!!
            linked.size == 1 -> TrackingPage.One(linked.single().tracker.id)
            else -> TrackingPage.Trackers
        }
    }

    /** Whether the menu stands on a page that has another one before it. */
    val deeper: Boolean
        get() = linked.let { linked ->
            when (current(linked)) {
                is TrackingPage.Date -> true
                is TrackingPage.One -> linked.size > 1
                TrackingPage.Trackers -> false
            }
        }

    suspend fun follow() {
        getTracks.subscribe(mangaId)
            .catch { logcat(LogPriority.ERROR, it) }
            .distinctUntilChanged()
            .collect(::show)
    }

    private fun show(tracks: List<Track>) {
        stored = trackerManager.loggedInTrackers().map { service -> TrackItem(tracks.find { it.trackerId == service.id }, service) }
        loading = false
    }

    /** The entries may have moved on elsewhere, and a save sends all of an entry. */
    fun opened() {
        open = true
        page = null
        failed.clear()
        scope.launch {
            saving.withLock {
                val faults = withTimeoutOrNull(RefreshMillis) { refreshTracks.await(mangaId) }.orEmpty()
                val context = Injekt.get<Application>()
                faults.forEach { (tracker, fault) ->
                    if (tracker != null) context.toast(context.stringResource(MR.strings.track_error, tracker.name, fault.message.orEmpty()))
                }
            }
        }
    }

    fun closed() {
        open = false
        flush()
    }

    /** Saves now what still waits. */
    fun flush() {
        waiting.keys.toList().forEach { key ->
            waiting.remove(key)?.cancel()
            changes[key]?.let { save(key, it) }
        }
    }

    fun setStatus(item: TrackItem, status: Long) =
        change(item, TrackField.Status, rest = false, TrackChange({ it.copy(status = status) }) { tracker, track -> tracker.setRemoteStatus(track, status) })

    fun setChapter(item: TrackItem, chapter: Int) =
        change(item, TrackField.Chapter, rest = true, TrackChange({ it.copy(lastChapterRead = chapter.toDouble()) }) { tracker, track -> tracker.setRemoteLastChapterRead(track, chapter) })

    fun setScore(item: TrackItem, index: Int) {
        val value = item.tracker.getScoreList()[index]
        val score = item.tracker.indexToScore(index)
        change(item, TrackField.Score, rest = true, TrackChange({ it.copy(score = score) }) { tracker, track -> tracker.setRemoteScore(track, value) })
    }

    /** Null takes the date away. */
    fun setDate(item: TrackItem, start: Boolean, date: LocalDate?) {
        val millis = date?.toMillis() ?: 0L
        if (start) {
            change(item, TrackField.Started, rest = false, TrackChange({ it.copy(startDate = millis) }) { tracker, track -> tracker.setRemoteStartDate(track, millis) })
        } else {
            change(item, TrackField.Finished, rest = false, TrackChange({ it.copy(finishDate = millis) }) { tracker, track -> tracker.setRemoteFinishDate(track, millis) })
        }
    }

    private fun change(item: TrackItem, field: TrackField, rest: Boolean, change: TrackChange) {
        val key = Key(item.tracker.id, field)
        failed.remove(key.trackerId)
        changes[key] = change
        waiting.remove(key)?.cancel()
        if (!rest) return save(key, change)
        waiting[key] = scope.launch {
            delay(RestMillis)
            waiting.remove(key)
            save(key, change)
        }
    }

    private fun save(key: Key, change: TrackChange) {
        scope.launch {
            saving.withLock {
                // A later change of the same value carries this one.
                if (changes[key] !== change) return@withLock
                val saved = send(key, change)
                show(getTracks.await(mangaId))
                if (changes[key] === change) changes.remove(key)
                if (!saved) {
                    failed[key.trackerId] = true
                    if (!open) {
                        val context = Injekt.get<Application>()
                        context.toast(context.stringResource(MR.strings.tsuzuki_tracking_not_saved, trackerManager.get(key.trackerId)?.name.orEmpty()))
                    }
                }
            }
        }
    }

    private suspend fun send(key: Key, change: TrackChange): Boolean {
        val tracker = trackerManager.get(key.trackerId) ?: return false
        val before = getTracks.await(mangaId).find { it.trackerId == key.trackerId } ?: return false
        if (change.shown(before) == before) return true
        val sent = before.toDbTrack()
        try {
            change.send(tracker, sent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to change the entry at ${tracker.name}" }
            return false
        }
        // A tracker keeps its own faults to itself, and stores an entry only after the service took it.
        val after = getTracks.await(mangaId).find { it.trackerId == key.trackerId }
        return after != null && after.holds(sent.toDomainTrack(idRequired = false))
    }

    private fun Track.holds(sent: Track?): Boolean = sent != null && status == sent.status && lastChapterRead == sent.lastChapterRead &&
        score == sent.score && startDate == sent.startDate && finishDate == sent.finishDate

    private companion object {
        const val RestMillis = 700L
        const val RefreshMillis = 15_000L
    }
}

@Composable
internal fun rememberTrackingMenuState(mangaId: Long): TrackingMenuState {
    val state = remember(mangaId) { TrackingMenuState(mangaId) }
    LaunchedEffect(state) { state.follow() }
    DisposableEffect(state) { onDispose { state.closed() } }
    return state
}

/** Linked trackers in stable order; unlinked logged-in trackers stay behind the Add tracker row. */
internal fun trackingPanelRows(items: List<TrackItem>): List<TrackItem> =
    items.filter { it.track != null }

/** "Ch. 12 / 248" style summary; null when the track has no progress data yet. */
internal fun trackingPanelChapterLabel(
    track: Track,
    chapterShortPattern: String,
    chapterOfTotalPattern: String,
): String? = when {
    track.lastChapterRead <= 0f && track.totalChapters <= 0 -> null
    track.totalChapters > 0 -> chapterOfTotalPattern.format(track.lastChapterRead.toInt(), track.totalChapters)
    else -> chapterShortPattern.format(track.lastChapterRead.toInt())
}

/** The highest chapter an entry can have. A service that does not know the last one takes any. */
internal fun Track.chapterLimit(): Int = if (totalChapters > 0) totalChapters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 10_000

/** The chapter a typed text stands for, or null when the entry cannot have it. */
internal fun Track.typedChapter(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 0..chapterLimit() }

/** Where the score of [track] stands in the tracker's own list. The first place is no score. */
internal fun Tracker.scoreIndex(track: Track): Int {
    val scores = getScoreList()
    if (track.score == 0.0 || scores.isEmpty()) return 0
    val shown = scores.indexOf(displayScore(track))
    if (shown >= 0) return shown
    return scores.indices.drop(1).minByOrNull { abs(indexToScore(it) - track.score) } ?: 0
}

private fun String.scoreNumber(): Double? = trim().replace(',', '.').toDoubleOrNull()

/** Stars and faces are stepped through; numbers can also be typed. */
internal fun Tracker.typesScores(): Boolean = getScoreList().drop(1).let { scores -> scores.isNotEmpty() && scores.all { it.scoreNumber() != null } }

/** The place in the tracker's list a typed score stands for, or null when it has no such score. */
internal fun Tracker.typedScore(text: String): Int? {
    val number = text.scoreNumber() ?: return null
    if (number == 0.0) return 0
    return getScoreList().indexOfFirst { it.scoreNumber() == number }.takeIf { it > 0 }
}

internal fun Long.toDay(): LocalDate? = takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }

internal fun LocalDate.toMillis(): Long = atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

private val FirstDay: LocalDate = LocalDate.of(1900, 1, 1)

/** A start is not after the end, an end not before the start, and neither is after [today]. */
internal fun Track.dayRange(start: Boolean, today: LocalDate): ClosedRange<LocalDate> {
    val from = if (start) FirstDay else startDate.toDay() ?: FirstDay
    val to = if (start) finishDate.toDay()?.let { minOf(it, today) } ?: today else today
    return minOf(from, to)..to
}
