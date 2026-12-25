// Adapted from Neko (https://github.com/nekomangaorg/Neko), Apache License 2.0. Modified for Tsuzuki.
package exh.md

import dev.errnolink.tsuzuki.mangadex.covers.CoverTrail
import exh.md.utils.FollowStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaDexPreferences(private val store: PreferenceStore = Injekt.get()) {
    fun readingSync() = store.getBoolean("reading_sync_bool", false)
    fun autoAddToLibrary() = store.getInt("auto_add_to_mangadex_library", 0)
    fun visibleRatings() = store.getStringSet("content_rating_options", setOf("safe", "suggestive"))
    fun showRatingFilter() = store.getBoolean("show_R18_filter", true)
    fun includeUnavailable() = store.getBoolean("include_unavailable", false)
    fun multiLanguage() = store.getBoolean("mangadex_multi_language", false)
    fun chapterLanguages() = store.getStringSet("mangadex_chapter_languages", setOf("en"))
    fun followsSyncEnabled() = store.getBoolean("mangadex_follows_sync_enabled", false)
    fun followsPullStatuses() = store.getStringSet("mangadex_follows_pull_statuses", setOf(FollowStatus.READING.toDex()))
    fun mangaLanguages(id: String) = store.getStringSet("mangadex_languages_$id", emptySet())
    fun blockedGroups() = store.getStringSet("blocked_scanlators", emptySet())
    fun blockedUploaders() = store.getStringSet("blocked_uploaders", emptySet())
    fun blockName(id: String) = store.getString("mangadex_block_name_$id", id)
    fun autoTrackDisabled() = store.getStringSet("mangadex_auto_track_disabled", emptySet())

    fun autoTrackEnabledServices(): Preference<Set<String>> = AutoTrackEnabledPreference(autoTrackDisabled())

    fun migrateAutoTrackSelection() {
        val previous = store.getStringSet("mangadex_auto_track_services", emptySet())
        if (previous.get().isEmpty()) return
        autoTrackDisabled().set(serviceCodes - previous.get())
        previous.delete()
    }

    fun autoTrackRatings() = store.getStringSet("mangadex_auto_track_ratings", setOf("safe", "suggestive"))
    fun dynamicCovers() = store.getBoolean("mangadex_dynamic_covers", false)
    fun manualCover(mangaId: Long) = store.getBoolean("mangadex_manual_cover_$mangaId", false)

    fun coverQuality() = store.getInt("mangadex_cover_quality", exh.md.utils.MangaDexCoverQuality.AUTOMATIC.value)
    fun dynamicCoverUrl(mangaId: String) = store.getString("mangadex_dynamic_cover_$mangaId", "")

    /** The picture behind a cover chosen in the gallery, so that it can be marked there. */
    fun chosenCover(mangaId: Long) = store.getString(Preference.appStateKey("mangadex_chosen_cover_$mangaId"), "")

    /** App state, so not in backups. */
    fun titlesWithCoverTrail() = store.getStringSet(Preference.appStateKey("mangadex_cover_trails"), emptySet())
    private fun coverTrailText(mangaId: Long) = store.getString(Preference.appStateKey("mangadex_cover_trail_$mangaId"), "")

    fun coverTrail(mangaId: Long): CoverTrail =
        coverTrailText(mangaId).get().takeIf { it.isNotEmpty() }
            ?.let { runCatching { Json.decodeFromString<CoverTrail>(it) }.getOrNull() } ?: CoverTrail()

    fun setCoverTrail(mangaId: Long, trail: CoverTrail?) {
        val titles = titlesWithCoverTrail()
        if (trail == null) {
            coverTrailText(mangaId).delete()
            titles.set(titles.get() - mangaId.toString())
        } else {
            coverTrailText(mangaId).set(Json.encodeToString(trail))
            titles.set(titles.get() + mangaId.toString())
        }
    }

    fun languages(sourceLanguage: String, mangaId: String? = null): List<String> {
        if (!multiLanguage().get()) return listOf(sourceLanguage)
        val enabled = chapterLanguages().get().ifEmpty { setOf(sourceLanguage) }
        val selected = mangaId?.let { mangaLanguages(it).get() }.orEmpty()
        return (if (selected.isEmpty()) enabled else enabled.intersect(selected)).sorted()
    }

    companion object {
        val ratings = listOf("safe", "suggestive", "erotica", "pornographic")
        val serviceCodes = setOf("al", "mal", "kt", "mu")
        val serviceNames = mapOf(
            "al" to "AniList",
            "mal" to "MyAnimeList",
            "kt" to "Kitsu",
            "mu" to "MangaUpdates",
        )

        fun effectiveServices(signedIn: Set<String>, disabled: Set<String>): Set<String> =
            serviceCodes.intersect(signedIn) - disabled

        fun autoFollowStatus(value: Int): FollowStatus? = when (value) {
            1 -> FollowStatus.PLAN_TO_READ
            2 -> FollowStatus.ON_HOLD
            3 -> FollowStatus.READING
            else -> null
        }
    }
}

private class AutoTrackEnabledPreference(private val disabled: Preference<Set<String>>) : Preference<Set<String>> {
    override fun key() = disabled.key()

    override fun get(): Set<String> = MangaDexPreferences.serviceCodes - disabled.get()

    override fun set(value: Set<String>) {
        disabled.set(MangaDexPreferences.serviceCodes - value)
    }

    override fun isSet() = disabled.isSet()

    override fun delete() = disabled.delete()

    override fun defaultValue(): Set<String> = MangaDexPreferences.serviceCodes

    override fun changes() = disabled.changes().map { MangaDexPreferences.serviceCodes - it }

    override fun stateIn(scope: CoroutineScope): StateFlow<Set<String>> =
        changes().stateIn(scope, SharingStarted.Eagerly, get())
}
