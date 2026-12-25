package dev.errnolink.tsuzuki.preference

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum

enum class DetailsHeader {
    CENTERED,
    CLASSIC,
}

/** What the bottom bar does while the page scrolls down. */
enum class BarHiding {
    /** It folds into the round button of the current tab, in the corner. */
    FOLD,

    /** It leaves the screen whole. */
    SLIDE,
}

class TsuzukiPreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun libraryProgressRing(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_library_progress_ring", true)

    fun detailsHeader(): Preference<DetailsHeader> =
        preferenceStore.getEnum("pref_details_header", DetailsHeader.CENTERED)

    fun blendSourceList(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_blend_source_list", false)

    fun barHiding(): Preference<BarHiding> =
        preferenceStore.getEnum("pref_bar_hiding", BarHiding.FOLD)

    /** Every cover shows the fold beside a book's spine. */
    fun bookEdge(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_book_edge", false)

    fun coverColourCard(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_cover_colour_card", true)

    /** "Colours from wallpaper" — page, surfaces, text and controls follow the Material You scheme (API 31+). */
    fun coloursFromWallpaper(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_colours_from_wallpaper", true)

    fun smartUpdate(): Preference<Boolean> =
        preferenceStore.getBoolean("pref_library_smart_update", false)

    /** Whether the stored release dates were worked out for smart updates. */
    fun smartDates() = preferenceStore.getBoolean(Preference.appStateKey("smart_update_dates"), false)

    fun nextSmartCheck() = preferenceStore.getLong(Preference.appStateKey("next_smart_check"), 0L)

    /** The reader said no to moving the old merged titles, so only Settings offers it. */
    fun mergeUpdateAsked() = preferenceStore.getBoolean(Preference.appStateKey("merge_update_asked"), false)

    fun nullRepairLastVersionCode(): Preference<Int> =
        preferenceStore.getInt("pref_null_repair_last_version_code", 0)
}
