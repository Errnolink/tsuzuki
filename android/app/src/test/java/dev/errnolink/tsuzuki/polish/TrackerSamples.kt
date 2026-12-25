package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.Collections
import tachiyomi.domain.track.model.Track as DomainTrack

/** A tracker that does not exist. It asks nobody and writes down what it is told. */
internal class MadeUpTracker(
    id: Long,
    name: String,
    private val picture: Int = R.drawable.brand_anilist,
    private val scores: List<String> = (0..10).map(Int::toString),
    override val supportsReadingDates: Boolean = true,
) : BaseTracker(id, name) {
    /** What reached the service: status, chapter, score, start, end. */
    val sent: MutableList<List<Any>> = Collections.synchronizedList(mutableListOf())

    @Volatile var broken = false

    /** While it is set, the service does not answer. */
    @Volatile var slow: CompletableDeferred<Unit>? = null

    override val isLoggedIn = true
    override val isLoggedInFlow: Flow<Boolean> = flowOf(true)
    override fun getLogo() = picture
    override fun getStatusList() = listOf(1L, 2L, 3L, 4L, 5L)
    override fun getStatus(status: Long) = when (status) {
        1L -> MR.strings.reading
        2L -> MR.strings.completed
        3L -> MR.strings.on_hold
        4L -> MR.strings.dropped
        5L -> MR.strings.plan_to_read
        else -> null
    }
    override fun getReadingStatus() = 1L
    override fun getRereadingStatus() = 6L
    override fun getCompletionStatus() = 2L
    override fun hasNotStartedReading(status: Long) = status == 5L
    override fun getScoreList(): ImmutableList<String> = scores.toImmutableList()
    override fun displayScore(track: DomainTrack): String = scores[track.score.toInt()]
    override suspend fun update(track: Track, didReadChapter: Boolean): Track {
        slow?.await()
        if (broken) throw IOException("The service did not answer")
        sent += listOf(track.status, track.last_chapter_read.toInt(), track.score.toInt(), track.started_reading_date, track.finished_reading_date)
        return track
    }
    override suspend fun bind(track: Track, hasReadChapters: Boolean) = track
    override suspend fun search(query: String) = emptyList<TrackSearch>()
    override suspend fun refresh(track: Track) = track
    override suspend fun login(username: String, password: String) = Unit
    override suspend fun updateUserConfig() = Unit
}

/** The app knows only these trackers from here on. */
internal fun useTrackers(vararg trackers: BaseTracker) {
    TrackerManager::class.java.getDeclaredField("trackers").apply { isAccessible = true }.set(Injekt.get<TrackerManager>(), trackers.toList())
}

/** Opening a page raises an entry to the chapter that was read here, so [chapter] is the last read one of title 2. */
internal fun link(
    tracker: BaseTracker,
    mangaId: Long,
    chapter: Double = 97.0,
    total: Long = 112,
    status: Long = 1,
    score: Double = 8.0,
    start: Long = 0,
    finish: Long = 0,
) = runBlocking {
    Injekt.get<InsertTrack>().await(
        DomainTrack(
            id = -1, mangaId = mangaId, trackerId = tracker.id, remoteId = 7, libraryId = null, title = "Sample", lastChapterRead = chapter,
            totalChapters = total, status = status, score = score, remoteUrl = "https://sample.invalid/7", startDate = start, finishDate = finish, private = false,
        ),
    )
}
