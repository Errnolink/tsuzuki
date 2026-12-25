package dev.errnolink.tsuzuki.mangadex

import exh.md.MangaDexPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class AutoTrackState(private val store: PreferenceStore = Injekt.get()) {
    private fun progressPref() = store.getString(PROGRESS_KEY, "")
    private fun signedInPref() = store.getStringSet(SIGNED_IN_KEY, emptySet())
    private fun summaryPref() = store.getString(SUMMARY_KEY, "")
    private fun noLinkPref() = store.getStringSet(NO_LINK_KEY, emptySet())

    fun progress(): AutoTrackProgress = progressPref().get().takeIf { it.isNotEmpty() }
        ?.let { runCatching { Json.decodeFromString<AutoTrackProgress>(it) }.getOrNull() } ?: AutoTrackProgress()

    fun setProgress(value: AutoTrackProgress) = progressPref().set(Json.encodeToString(value))

    fun clearProgress() = progressPref().delete()

    /** The reader signed in to [services]. Every title is still open for them, however far the run got before. */
    fun signedIn(services: Set<String>) = signedInPref().set(signedInPref().get() + services)

    /** The sign-ins since this was asked last. */
    fun takeSignedIn(): Set<String> = signedInPref().get().also { if (it.isNotEmpty()) signedInPref().delete() }

    fun summary(): String = summaryPref().get()

    fun setSummary(value: String) {
        summaryPref().set(value)
    }

    fun cacheNoLink(mangaId: Long, services: Collection<String>, nowMs: Long) {
        if (services.isEmpty()) return
        val fresh = noLinkPref().get().filter { entry -> parseNoLink(entry)?.let { nowMs - it.third < NO_LINK_TTL_MS } == true }
        noLinkPref().set(fresh.toSet() + services.map { encodeNoLink(mangaId, it, nowMs) })
    }

    fun activeNoLink(nowMs: Long): Map<Long, Set<String>> = activeNoLinkPairs(noLinkPref().get(), nowMs)

    companion object {
        /** App state, so not in backups: another phone has other ids. */
        val PROGRESS_KEY = Preference.appStateKey("tsuzuki_auto_track_progress")
        val SIGNED_IN_KEY = Preference.appStateKey("tsuzuki_auto_track_signed_in")
        const val SUMMARY_KEY = "tsuzuki_auto_track_summary"

        /** A new name, because the old list also holds every title that was tried during an outage, and all of AniList. */
        val NO_LINK_KEY = Preference.appStateKey("tsuzuki_auto_track_nolink")
        const val NO_LINK_TTL_MS = 30L * 24 * 60 * 60 * 1000

        fun encodeNoLink(mangaId: Long, service: String, nowMs: Long) = "$mangaId|$service|$nowMs"

        fun parseNoLink(entry: String): Triple<Long, String, Long>? {
            val parts = entry.split("|")
            if (parts.size != 3) return null
            val mangaId = parts[0].toLongOrNull() ?: return null
            val at = parts[2].toLongOrNull() ?: return null
            return Triple(mangaId, parts[1], at)
        }

        fun activeNoLinkPairs(entries: Set<String>, nowMs: Long, ttlMs: Long = NO_LINK_TTL_MS): Map<Long, Set<String>> =
            entries.mapNotNull(::parseNoLink)
                .filter { (_, _, at) -> nowMs - at < ttlMs }
                .groupBy({ it.first }, { it.second })
                .mapValues { it.value.toSet() }
    }
}

data class AutoTrackCandidate(
    val mangaId: Long,
    val services: Set<String>,
)

fun buildCandidates(
    favorites: List<Pair<Long, Long>>,
    mergedMdChildIds: Set<Long>,
    mdSourceIds: Set<Long>,
    mergedSourceId: Long,
    tracksByMangaId: Map<Long, Set<Long>>,
    trackerIdsByService: Map<String, Long>,
    signedIn: Set<String>,
    disabled: Set<String>,
    activeNoLink: Map<Long, Set<String>>,
): List<AutoTrackCandidate> {
    val wanted = MangaDexPreferences.effectiveServices(signedIn, disabled)
    return favorites.mapNotNull { (id, source) ->
        val isMangaDex = source in mdSourceIds || (source == mergedSourceId && id in mergedMdChildIds)
        if (!isMangaDex) return@mapNotNull null
        val tracked = tracksByMangaId[id] ?: emptySet()
        val missing = wanted.filter { service -> trackerIdsByService[service] !in tracked } -
            (activeNoLink[id] ?: emptySet())
        if (missing.isEmpty()) null else AutoTrackCandidate(id, missing.toSet())
    }.sortedBy { it.mangaId }
}

fun groupedCount(value: Int): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()

fun buildSummary(
    linkedByService: Map<String, Int>,
    alreadyLinked: Int,
    noLinkTitles: Int,
    skippedByRating: Int,
    unchecked: Int = 0,
): String {
    val parts = mutableListOf<String>()
    val linkedParts = MangaDexPreferences.serviceCodes
        .mapNotNull { code -> linkedByService[code]?.takeIf { it > 0 }?.let { code to it } }
        .map { (code, count) -> "${groupedCount(count)} titles to ${MangaDexPreferences.serviceNames.getValue(code)}" }
    parts += if (linkedParts.isEmpty()) "No titles linked" else "Linked " + linkedParts.joinToString(" and ")
    if (alreadyLinked > 0) parts += "${groupedCount(alreadyLinked)} already linked"
    if (noLinkTitles > 0) parts += "${groupedCount(noLinkTitles)} have no link on MangaDex"
    if (skippedByRating > 0) parts += "${groupedCount(skippedByRating)} skipped by content rating"
    if (unchecked > 0) parts += "${groupedCount(unchecked)} could not be checked"
    return parts.joinToString(". ") + "."
}

/** Lets one caller through every [intervalMs]. */
internal class AutoTrackPacer(private val intervalMs: Long, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val turn = Mutex()
    private var last: Long? = null

    suspend fun gate() = turn.withLock {
        last?.let { delay(it + intervalMs - now()) }
        last = now()
    }
}
