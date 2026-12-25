package eu.kanade.tachiyomi.data.track.mangabaka

import dev.errnolink.tsuzuki.data.track.TrackerPerson
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.DeletableTracker
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaOAuth
import eu.kanade.tachiyomi.data.track.mangabaka.dto.MangaBakaUserProfile
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.Json
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy
import tachiyomi.domain.track.model.Track as DomainTrack

/** After Mihon's MangaBaka (Apache 2.0). It exists only in a build that has an app ID for the site. */
class MangaBaka(id: Long) : BaseTracker(id, "MangaBaka"), DeletableTracker {

    private val json: Json by injectLazy()

    private val interceptor by lazy { MangaBakaInterceptor(this) }
    private val api by lazy { MangaBakaApi(id, client, interceptor) }

    override val supportsReadingDates: Boolean = true
    override val supportsPrivateTracking: Boolean = true

    private val defaultStatusPreference by lazy { trackPreferences.mangabakaDefaultStatus() }
    private val scorePreference by lazy { trackPreferences.mangabakaScoreType() }

    override fun getLogo(): Int = R.drawable.brand_mangabaka

    override fun getStatusList(): List<Long> = listOf(READING, COMPLETED, PAUSED, DROPPED, PLAN_TO_READ, REREADING, CONSIDERING)

    override fun getStatus(status: Long): StringResource? = when (status) {
        READING -> MR.strings.reading
        COMPLETED -> MR.strings.completed
        PAUSED -> MR.strings.paused
        DROPPED -> MR.strings.dropped
        PLAN_TO_READ -> MR.strings.plan_to_read
        REREADING -> MR.strings.repeating
        CONSIDERING -> MR.strings.considering
        else -> null
    }

    override fun getReadingStatus(): Long = READING

    override fun getRereadingStatus(): Long = REREADING

    override fun getCompletionStatus(): Long = COMPLETED

    // A score is always 0 to 100. What the reader chose on the site only sets the steps
    override fun getScoreList(): ImmutableList<String> = scores().map(Int::toString).toImmutableList()

    override fun get10PointScore(track: DomainTrack): Double = track.score / 10.0

    override fun indexToScore(index: Int): Double = scores().elementAt(index).toDouble()

    override fun displayScore(track: DomainTrack): String = track.score.toInt().toString()

    private fun scores(): IntProgression = 0..100 step when (scorePreference.get()) {
        STEP_5 -> 5
        STEP_10 -> 10
        STEP_20 -> 20
        STEP_25 -> 25
        else -> 1
    }

    override suspend fun update(track: Track, didReadChapter: Boolean): Track {
        if (track.status != COMPLETED && didReadChapter) {
            if (track.total_chapters > 0 && track.last_chapter_read.toLong() == track.total_chapters) {
                track.status = COMPLETED
                track.finished_reading_date = System.currentTimeMillis()
            } else if (track.status != REREADING) {
                track.status = READING
                if (track.last_chapter_read == 1.0) {
                    track.started_reading_date = System.currentTimeMillis()
                }
            }
        }

        return api.updateLibManga(track)
    }

    override suspend fun bind(track: Track, hasReadChapters: Boolean): Track {
        val remoteTrack = api.findLibManga(track)
        return if (remoteTrack != null) {
            track.copyPersonalFrom(remoteTrack, copyRemotePrivate = false)
            track.copySeriesFrom(remoteTrack)

            if (track.status != COMPLETED && track.status != REREADING && hasReadChapters) {
                track.status = READING
            }

            update(track)
        } else {
            // Set default fields if it's not found in the list
            track.status = if (hasReadChapters) READING else defaultStatus()
            track.score = 0.0

            api.addLibManga(track)
        }
    }

    override suspend fun search(query: String): List<TrackSearch> {
        if (query.startsWith(SEARCH_ID_PREFIX)) {
            query.substringAfter(SEARCH_ID_PREFIX).trim().toLongOrNull()?.let { id ->
                return listOfNotNull(api.getMangaDetails(id))
            }
        }

        return api.search(query)
    }

    override suspend fun refresh(track: Track): Track {
        val remoteTrack = api.findLibManga(track) ?: throw Exception("Could not find manga")
        track.copyPersonalFrom(remoteTrack)
        track.copySeriesFrom(remoteTrack)
        return track
    }

    private fun Track.copySeriesFrom(other: Track) {
        remote_id = other.remote_id
        title = other.title
        total_chapters = other.total_chapters
        tracking_url = other.tracking_url
    }

    override suspend fun delete(track: DomainTrack) {
        api.deleteLibManga(track)
    }

    override suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata = api.getMangaMetadata(track)

    override suspend fun searchById(id: String): TrackSearch? = id.toLongOrNull()?.let { api.getMangaDetails(it) }

    override suspend fun login(username: String, password: String) {
        interceptor.signIn(
            token = { api.getAccessToken(code = password, codeVerifier = username) },
            profile = api::getCurrentUser,
            person = { TrackerPerson(it.name, setOf(TrackerPerson.id(it.id))) },
        ) { oauth, user ->
            saveCredentials(user.id, oauth.accessToken)
            keep(user)
        }
    }

    override fun logout() {
        interceptor.signOut {
            super.logout()
            trackPreferences.trackToken(this).delete()
        }
    }

    override suspend fun updateUserConfig() = keep(api.getCurrentUser())

    private fun keep(user: MangaBakaUserProfile) {
        saveDisplayUsername(user.name)
        scorePreference.set(user.ratingSteps?.let { "STEP_$it" }?.takeIf { it in STEPS } ?: STEP_1)
        defaultStatusPreference.set(user.libraryDefaultStatus?.takeIf { it == PREF_CONSIDERING } ?: PREF_PTR)
    }

    private fun defaultStatus(): Long = if (defaultStatusPreference.get() == PREF_CONSIDERING) CONSIDERING else PLAN_TO_READ

    fun saveOAuth(oAuth: MangaBakaOAuth?) {
        trackPreferences.trackToken(this).set(json.encodeToString(oAuth))
    }

    fun loadOAuth(): MangaBakaOAuth? = try {
        json.decodeFromString<MangaBakaOAuth>(trackPreferences.trackToken(this).get())
    } catch (_: Exception) {
        null
    }

    override fun hasNotStartedReading(status: Long): Boolean = status == PLAN_TO_READ || status == CONSIDERING

    companion object {
        const val READING = 1L
        const val COMPLETED = 2L
        const val PAUSED = 3L
        const val DROPPED = 4L
        const val PLAN_TO_READ = 5L
        const val REREADING = 6L
        const val CONSIDERING = 7L

        const val PREF_CONSIDERING = "considering"
        const val PREF_PTR = "plan_to_read"

        const val STEP_1 = "STEP_1"
        const val STEP_5 = "STEP_5"
        const val STEP_10 = "STEP_10"
        const val STEP_20 = "STEP_20"
        const val STEP_25 = "STEP_25"
        private val STEPS = setOf(STEP_1, STEP_5, STEP_10, STEP_20, STEP_25)

        private const val SEARCH_ID_PREFIX = "id:"
    }
}
