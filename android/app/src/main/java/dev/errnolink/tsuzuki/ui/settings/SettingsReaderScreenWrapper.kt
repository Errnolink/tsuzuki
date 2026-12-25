package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import dev.errnolink.tsuzuki.reader.PagePreloadPolicy
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.tachiyomi.ui.reader.setting.ReaderBottomButton
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.Companion.zoomWideImagesAllowedList
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.WebtoonScaleType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import eu.kanade.tachiyomi.util.system.hasDisplayCutout
import java.text.NumberFormat
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object TsuzukiSettingsReaderScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiSettingsReaderScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_reader

    @Composable
    override fun Content() = TsuzukiPreferenceContent()

    val prefKeys: Set<String> = setOf(
        "pref_default_reading_mode_key",
        "pref_double_tap_anim_speed",
        "pref_show_reading_mode",
        "reader_navigation_overlay_on_start",
        "reader_navigation_smaller_tap_zone",
        "pref_force_horz_seekbar",
        "pref_show_vert_seekbar_landscape",
        "pref_left_handed_vertical_seekbar",
        "pref_default_orientation_type_key",
        "pref_reader_theme_key",
        "fullscreen",
        "cutout_short",
        "pref_keep_screen_on_key",
        "pref_show_page_number_key",
        "pref_reader_progress_line",
        "pref_reader_flash",
        "pref_reader_flash_duration",
        "pref_reader_flash_interval",
        "pref_reader_flash_mode",
        "pref_reader_eink_mode",
        "pref_reader_split_tall_pages",
        "skip_read",
        "skip_filtered",
        "skip_dupe",
        "always_show_chapter_transition",
        "reader_navigation_mode_pager",
        "reader_tapping_inverted",
        "pref_image_scale_type_key",
        "pref_zoom_start_key",
        "crop_borders",
        "pref_enable_transitions_pager_key",
        "landscape_zoom",
        "landscape_zoom_type",
        "paged_disable_zoom_in",
        "pref_enable_double_tap_zoom_paged",
        "navigate_pan",
        "pref_dual_page_split",
        "pref_dual_page_rotate",
        "pref_dual_page_rotate_invert",
        "page_layout",
        "invert_double_pages",
        "center_margin_type",
        "reader_navigation_mode_webtoon",
        "reader_tapping_inverted_webtoon",
        "pref_webtoon_scale_type_key",
        "pref_webtoon_smart_scale_long_strip_gap",
        "webtoon_side_padding",
        "reader_hide_threshold",
        "crop_borders_webtoon",
        "pref_dual_page_split_webtoon",
        "pref_dual_page_invert_webtoon",
        "pref_dual_page_rotate_webtoon",
        "pref_dual_page_rotate_invert_webtoon",
        "pref_enable_double_tap_zoom_webtoon",
        "pref_enable_pinch_to_zoom_webtoon",
        "webtoon_disable_zoom_out",
        "pref_enable_transitions_webtoon_key",
        "crop_borders_continues_vertical",
        "reader_volume_keys",
        "reader_volume_keys_inverted",
        "reader_long_tap",
        "create_folder_per_manga",
        "reader_bottom_buttons",
        "eh_preload_size",
        "eh_reader_threads",
        "eh_cache_size",
        "eh_aggressive_page_loading",
        "eh_reader_instant_retry",
        "eh_preserve_reading_position",
        "eh_use_auto_webtoon",
        "archive_reader_mode",
    )

    @Composable
    override fun getPreferences(): List<Preference> {
        val readerPreferences = remember { Injekt.get<ReaderPreferences>() }
        return listOf(
            readingMode(readerPreferences),
            display(readerPreferences),
            eInk(readerPreferences),
            skipping(readerPreferences),
            pager(readerPreferences),
            pagerZoom(readerPreferences),
            dualPages(readerPreferences),
            webtoon(readerPreferences),
            webtoonDualPages(readerPreferences),
            webtoonZoom(readerPreferences),
            vertical(readerPreferences),
            navigation(readerPreferences),
            advanced(readerPreferences),
        )
    }

    @Composable
    private fun readingMode(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val forceHorizontalSeekbar by readerPreferences.forceHorizontalSeekbar().collectAsState()

        return Preference.PreferenceGroup(
            title = "Reading mode",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.defaultReadingMode(),
                    entries = ReadingMode.entries.drop(1)
                        .associate { it.flagValue to stringResource(it.stringRes) }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_viewer_type),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.doubleTapAnimSpeed(),
                    entries = persistentMapOf(
                        1 to stringResource(MR.strings.double_tap_anim_speed_0),
                        500 to stringResource(MR.strings.double_tap_anim_speed_normal),
                        250 to stringResource(MR.strings.double_tap_anim_speed_fast),
                    ),
                    title = "Double-tap zoom animation",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.showReadingMode(),
                    title = stringResource(MR.strings.pref_show_reading_mode),
                    subtitle = stringResource(MR.strings.pref_show_reading_mode_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.showNavigationOverlayOnStart(),
                    title = stringResource(MR.strings.pref_show_navigation_mode),
                    subtitle = stringResource(MR.strings.pref_show_navigation_mode_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.smallerTapZone(),
                    title = stringResource(KMR.strings.pref_viewer_nav_smaller_tap_zone),
                    subtitle = "Shrinks the tap zones that turn pages",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.forceHorizontalSeekbar(),
                    title = stringResource(SYMR.strings.pref_force_horz_seekbar),
                    subtitle = stringResource(SYMR.strings.pref_force_horz_seekbar_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.landscapeVerticalSeekbar(),
                    title = stringResource(SYMR.strings.pref_show_vert_seekbar_landscape),
                    subtitle = stringResource(SYMR.strings.pref_show_vert_seekbar_landscape_summary),
                    enabled = !forceHorizontalSeekbar,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.leftVerticalSeekbar(),
                    title = stringResource(SYMR.strings.pref_left_handed_vertical_seekbar),
                    subtitle = stringResource(SYMR.strings.pref_left_handed_vertical_seekbar_summary),
                    enabled = !forceHorizontalSeekbar,
                ),
            ),
        )
    }

    @Composable
    private fun display(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val fullscreenPref = readerPreferences.fullscreen()
        val fullscreen by fullscreenPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Display",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.defaultOrientationType(),
                    entries = ReaderOrientation.entries.drop(1)
                        .associate { it.flagValue to stringResource(it.stringRes) }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_rotation_type),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.readerTheme(),
                    entries = persistentMapOf(
                        1 to stringResource(MR.strings.black_background),
                        2 to stringResource(MR.strings.gray_background),
                        0 to stringResource(MR.strings.white_background),
                        3 to stringResource(MR.strings.automatic_background),
                    ),
                    title = stringResource(MR.strings.pref_reader_theme),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = fullscreenPref,
                    title = stringResource(MR.strings.pref_fullscreen),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.drawUnderCutout(),
                    title = stringResource(MR.strings.pref_cutout_short),
                    enabled = LocalView.current.hasDisplayCutout() && fullscreen,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.keepScreenOn(),
                    title = stringResource(MR.strings.pref_keep_screen_on),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.showPageNumber(),
                    title = stringResource(MR.strings.pref_show_page_number),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.progressLine(),
                    entries = ReaderPreferences.ProgressLine.entries.associateWith { stringResource(it.titleRes) }.toImmutableMap(),
                    title = stringResource(MR.strings.pref_progress_line),
                ),
            ),
        )
    }

    @Composable
    private fun eInk(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val flashPageState by readerPreferences.flashOnPageChange().collectAsState()

        val flashMillisPref = readerPreferences.flashDurationMillis()
        val flashMillis by flashMillisPref.collectAsState()

        val flashIntervalPref = readerPreferences.flashPageInterval()
        val flashInterval by flashIntervalPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "E-Ink",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.flashOnPageChange(),
                    title = stringResource(MR.strings.pref_flash_page),
                    subtitle = stringResource(MR.strings.pref_flash_page_summ),
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = flashMillis / ReaderPreferences.MILLI_CONVERSION,
                    valueRange = 1..15,
                    title = stringResource(MR.strings.pref_flash_duration),
                    valueString = stringResource(MR.strings.pref_flash_duration_summary, flashMillis),
                    enabled = flashPageState,
                    onValueChanged = { flashMillisPref.set(it * ReaderPreferences.MILLI_CONVERSION) },
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = flashInterval,
                    valueRange = 1..10,
                    title = stringResource(MR.strings.pref_flash_page_interval),
                    valueString = pluralStringResource(MR.plurals.pref_pages, flashInterval, flashInterval),
                    enabled = flashPageState,
                    onValueChanged = { flashIntervalPref.set(it) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.flashColor(),
                    entries = persistentMapOf(
                        ReaderPreferences.FlashColor.BLACK to stringResource(MR.strings.pref_flash_style_black),
                        ReaderPreferences.FlashColor.WHITE to stringResource(MR.strings.pref_flash_style_white),
                        ReaderPreferences.FlashColor.WHITE_BLACK
                            to stringResource(MR.strings.pref_flash_style_white_black),
                    ),
                    title = stringResource(MR.strings.pref_flash_with),
                    enabled = flashPageState,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.eInkMode(),
                    title = stringResource(MR.strings.tsuzuki_eink_16bit),
                ),
            ),
        )
    }

    @Composable
    private fun skipping(readerPreferences: ReaderPreferences): Preference.PreferenceGroup =
        Preference.PreferenceGroup(
            title = "Skipping",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.skipRead(),
                    title = stringResource(MR.strings.pref_skip_read_chapters),
                    subtitle = "Jumps past chapters you have already read when opening a manga",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.skipFiltered(),
                    title = stringResource(MR.strings.pref_skip_filtered_chapters),
                    subtitle = "Jumps past chapters hidden by your filters when opening a manga",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.skipDupe(),
                    title = stringResource(MR.strings.pref_skip_dupe_chapters),
                    subtitle = "Jumps past duplicate chapters when opening a manga",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.alwaysShowChapterTransition(),
                    title = stringResource(MR.strings.pref_always_show_chapter_transition),
                    subtitle = "Shows the chapter name page between chapters even when skipping",
                ),
            ),
        )

    @Composable
    private fun pager(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val navModePref = readerPreferences.navigationModePager()
        val navMode by navModePref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Pager",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = navModePref,
                    entries = ReaderPreferences.TapZones
                        .mapIndexed { index, it -> index to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_viewer_nav),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.pagerNavInverted(),
                    entries = persistentListOf(
                        ReaderPreferences.TappingInvertMode.NONE,
                        ReaderPreferences.TappingInvertMode.HORIZONTAL,
                        ReaderPreferences.TappingInvertMode.VERTICAL,
                        ReaderPreferences.TappingInvertMode.BOTH,
                    )
                        .associateWith { stringResource(it.titleRes) }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_read_with_tapping_inverted),
                    enabled = navMode != 5,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.imageScaleType(),
                    entries = ReaderPreferences.ImageScaleType
                        .mapIndexed { index, it -> index + 1 to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = "Image scaling",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.zoomStart(),
                    entries = ReaderPreferences.ZoomStart
                        .mapIndexed { index, it -> index + 1 to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_zoom_start),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.cropBorders(),
                    title = stringResource(MR.strings.pref_crop_borders),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.pageTransitionsPager(),
                    title = stringResource(MR.strings.pref_page_transitions),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.navigateToPan(),
                    title = stringResource(MR.strings.pref_navigate_pan),
                    enabled = navMode != 5,
                ),
            ),
        )
    }

    @Composable
    private fun pagerZoom(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val landscapeZoomPref = readerPreferences.landscapeZoom()
        val pagedDisableZoomInPref = readerPreferences.pagedDisableZoomIn()
        val imageScaleType by readerPreferences.imageScaleType().collectAsState()
        val landscapeZoom by landscapeZoomPref.collectAsState()
        val pagedDisableZoomIn by pagedDisableZoomInPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Pager zoom",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = landscapeZoomPref,
                    title = stringResource(MR.strings.pref_landscape_zoom),
                    enabled = imageScaleType in zoomWideImagesAllowedList,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.landscapeZoomType(),
                    entries = ReaderPreferences.LandscapeZoomScaleType.entries
                        .associateWith { stringResource(it.titleRes) }
                        .toImmutableMap(),
                    title = stringResource(KMR.strings.pref_landscape_zoom_type),
                    enabled = landscapeZoom && imageScaleType in zoomWideImagesAllowedList,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pagedDisableZoomInPref,
                    title = stringResource(KMR.strings.pref_paged_disable_zoom_in),
                    subtitle = "Turns off pinch and double-tap zoom in",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.pagedDoubleTapZoomEnabled(),
                    title = stringResource(MR.strings.pref_double_tap_zoom),
                    enabled = !pagedDisableZoomIn,
                ),
            ),
        )
    }

    @Composable
    private fun dualPages(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val dualPageSplitPref = readerPreferences.dualPageSplitPaged()
        val rotateToFitPref = readerPreferences.dualPageRotateToFit()
        val pageLayout by readerPreferences.pageLayout().collectAsState()
        val rotateToFit by rotateToFitPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Dual pages",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.pageLayout(),
                    entries = ReaderPreferences.PageLayouts
                        .mapIndexed { index, it -> index to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = stringResource(SYMR.strings.page_layout),
                    subtitle = stringResource(SYMR.strings.automatic_can_still_switch),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = dualPageSplitPref,
                    title = stringResource(MR.strings.pref_dual_page_split),
                    onValueChanged = {
                        rotateToFitPref.set(false)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rotateToFitPref,
                    title = stringResource(MR.strings.pref_page_rotate),
                    onValueChanged = {
                        dualPageSplitPref.set(false)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.dualPageRotateToFitInvert(),
                    title = stringResource(MR.strings.pref_page_rotate_invert),
                    enabled = rotateToFit,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.invertDoublePages(),
                    title = stringResource(SYMR.strings.invert_double_pages),
                    subtitle = "Swaps the two pages shown side by side",
                    enabled = pageLayout != PagerConfig.PageLayout.SINGLE_PAGE,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.centerMarginType(),
                    entries = ReaderPreferences.CenterMarginTypes
                        .mapIndexed { index, it -> index to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = "Center margin",
                    subtitle = stringResource(SYMR.strings.pref_center_margin_summary),
                ),
            ),
        )
    }

    @Composable
    private fun webtoon(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val numberFormat = remember { NumberFormat.getPercentInstance() }
        val navModePref = readerPreferences.navigationModeWebtoon()
        val webtoonSidePaddingPref = readerPreferences.webtoonSidePadding()
        val navMode by navModePref.collectAsState()
        val webtoonSidePadding by webtoonSidePaddingPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Webtoon",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = navModePref,
                    entries = ReaderPreferences.TapZones
                        .mapIndexed { index, it -> index to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_viewer_nav),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.webtoonNavInverted(),
                    entries = persistentListOf(
                        ReaderPreferences.TappingInvertMode.NONE,
                        ReaderPreferences.TappingInvertMode.HORIZONTAL,
                        ReaderPreferences.TappingInvertMode.VERTICAL,
                        ReaderPreferences.TappingInvertMode.BOTH,
                    )
                        .associateWith { stringResource(it.titleRes) }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.pref_read_with_tapping_inverted),
                    enabled = navMode != 5,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.webtoonScaleType(),
                    entries = WebtoonScaleType.entries
                        .associateWith { stringResource(it.titleRes) }
                        .toImmutableMap(),
                    title = "Image scaling",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.longStripGapSmartScale(),
                    title = "Smart scale images with gaps",
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = webtoonSidePadding,
                    valueRange = ReaderPreferences.let {
                        it.WEBTOON_PADDING_MIN..it.WEBTOON_PADDING_MAX
                    },
                    title = stringResource(MR.strings.pref_webtoon_side_padding),
                    valueString = numberFormat.format(webtoonSidePadding / 100f),
                    onValueChanged = { webtoonSidePaddingPref.set(it) },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.cropBordersWebtoon(),
                    title = stringResource(MR.strings.pref_crop_borders),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.useAutoWebtoon(),
                    title = stringResource(SYMR.strings.auto_webtoon_mode),
                    subtitle = stringResource(SYMR.strings.auto_webtoon_mode_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.splitTallPages(),
                    title = stringResource(MR.strings.tsuzuki_split_tall_pages),
                ),
            ),
        )
    }

    @Composable
    private fun webtoonDualPages(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val dualPageSplitPref = readerPreferences.dualPageSplitWebtoon()
        val rotateToFitPref = readerPreferences.dualPageRotateToFitWebtoon()
        val dualPageSplit by dualPageSplitPref.collectAsState()
        val rotateToFit by rotateToFitPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Webtoon dual pages",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = dualPageSplitPref,
                    title = stringResource(MR.strings.pref_dual_page_split),
                    onValueChanged = {
                        rotateToFitPref.set(false)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.dualPageInvertWebtoon(),
                    title = stringResource(MR.strings.pref_dual_page_invert),
                    subtitle = stringResource(MR.strings.pref_dual_page_invert_summary),
                    enabled = dualPageSplit,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rotateToFitPref,
                    title = stringResource(MR.strings.pref_page_rotate),
                    onValueChanged = {
                        dualPageSplitPref.set(false)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.dualPageRotateToFitInvertWebtoon(),
                    title = stringResource(MR.strings.pref_page_rotate_invert),
                    enabled = rotateToFit,
                ),
            ),
        )
    }

    @Composable
    private fun webtoonZoom(readerPreferences: ReaderPreferences): Preference.PreferenceGroup =
        Preference.PreferenceGroup(
            title = "Webtoon zoom & transitions",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.webtoonDoubleTapZoomEnabled(),
                    title = stringResource(MR.strings.pref_double_tap_zoom),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.webtoonPinchToZoomEnabled(),
                    title = stringResource(KMR.strings.pref_pinch_to_zoom),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.webtoonDisableZoomOut(),
                    title = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
                    subtitle = "Prevents zooming out below normal size",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.pageTransitionsWebtoon(),
                    title = stringResource(MR.strings.pref_page_transitions),
                ),
            ),
        )

    @Composable
    private fun vertical(readerPreferences: ReaderPreferences): Preference.PreferenceGroup =
        Preference.PreferenceGroup(
            title = "Vertical",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.cropBordersContinuousVertical(),
                    title = stringResource(MR.strings.pref_crop_borders),
                ),
            ),
        )

    @Composable
    private fun navigation(readerPreferences: ReaderPreferences): Preference.PreferenceGroup {
        val readWithVolumeKeysPref = readerPreferences.readWithVolumeKeys()
        val readWithVolumeKeys by readWithVolumeKeysPref.collectAsState()

        return Preference.PreferenceGroup(
            title = "Navigation & actions",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = readWithVolumeKeysPref,
                    title = "Volume keys turn pages",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.readWithVolumeKeysInverted(),
                    title = stringResource(MR.strings.pref_read_with_volume_keys_inverted),
                    subtitle = "Swaps which volume key turns the page",
                    enabled = readWithVolumeKeys,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.readWithLongTap(),
                    title = stringResource(MR.strings.pref_read_with_long_tap),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.folderPerManga(),
                    title = stringResource(MR.strings.pref_create_folder_per_manga),
                    subtitle = stringResource(MR.strings.pref_create_folder_per_manga_summary),
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = readerPreferences.readerBottomButtons(),
                    entries = ReaderBottomButton.entries
                        .associate { it.value to stringResource(it.stringRes) }
                        .toImmutableMap(),
                    title = "Reader bottom buttons",
                    subtitle = stringResource(SYMR.strings.reader_bottom_buttons_summary),
                ),
            ),
        )
    }

    @Composable
    private fun advanced(readerPreferences: ReaderPreferences): Preference.PreferenceGroup =
        Preference.PreferenceGroup(
            title = "Advanced",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.preloadSize(),
                    entries = persistentMapOf(
                        PagePreloadPolicy.LOOKAHEAD to stringResource(MR.strings.tsuzuki_preload_amount_3_pages),
                        4 to stringResource(SYMR.strings.reader_preload_amount_4_pages),
                        6 to stringResource(SYMR.strings.reader_preload_amount_6_pages),
                        8 to stringResource(SYMR.strings.reader_preload_amount_8_pages),
                        10 to stringResource(SYMR.strings.reader_preload_amount_10_pages),
                        12 to stringResource(SYMR.strings.reader_preload_amount_12_pages),
                        14 to stringResource(SYMR.strings.reader_preload_amount_14_pages),
                        16 to stringResource(SYMR.strings.reader_preload_amount_16_pages),
                        20 to stringResource(SYMR.strings.reader_preload_amount_20_pages),
                    ),
                    title = "Preload pages ahead",
                    subtitle = stringResource(SYMR.strings.reader_preload_amount_summary),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.readerThreads(),
                    title = "Page download threads",
                    subtitle = stringResource(SYMR.strings.download_threads_summary),
                    entries = (1..4).associateWith { it.toString() }.toImmutableMap(),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.cacheSize(),
                    title = "Page cache size",
                    subtitle = stringResource(SYMR.strings.reader_cache_size_summary),
                    entries = persistentMapOf(
                        "50" to "50 MB",
                        "75" to "75 MB",
                        "100" to "100 MB",
                        "150" to "150 MB",
                        "250" to "250 MB",
                        "500" to "500 MB",
                        "750" to "750 MB",
                        "1000" to "1 GB",
                        "1500" to "1.5 GB",
                        "2000" to "2 GB",
                        "2500" to "2.5 GB",
                        "3000" to "3 GB",
                        "3500" to "3.5 GB",
                        "4000" to "4 GB",
                        "4500" to "4.5 GB",
                        "5000" to "5 GB",
                    ),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.aggressivePageLoading(),
                    title = stringResource(SYMR.strings.aggressively_load_pages),
                    subtitle = stringResource(SYMR.strings.aggressively_load_pages_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.readerInstantRetry(),
                    title = stringResource(SYMR.strings.skip_queue_on_retry),
                    subtitle = stringResource(SYMR.strings.skip_queue_on_retry_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = readerPreferences.preserveReadingPosition(),
                    title = stringResource(SYMR.strings.preserve_reading_position),
                    subtitle = "Reopens finished chapters at the page you left off",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = readerPreferences.archiveReaderMode(),
                    entries = ReaderPreferences.archiveModeTypes
                        .mapIndexed { index, it -> index to stringResource(it) }
                        .toMap()
                        .toImmutableMap(),
                    title = "Open archives as",
                    subtitle = stringResource(SYMR.strings.pref_archive_reader_mode_summary),
                ),
            ),
        )
}
