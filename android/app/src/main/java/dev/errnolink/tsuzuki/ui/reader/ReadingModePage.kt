package dev.errnolink.tsuzuki.ui.reader

import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

/** What the short sheet leaves out: the rarer choices for the way of reading that is on. */
@Composable
internal fun RestOfReadingOptions(screenModel: ReaderSettingsScreenModel, mode: ReadingMode) {
    RotationChoice(screenModel)
    if (mode.type == ReadingMode.ViewerType.Webtoon) {
        WebtoonViewerSettings(screenModel, mode, rest = true)
        if (mode == ReadingMode.CONTINUOUS_VERTICAL) WebtoonWithGapsViewerSettings(screenModel, rest = true)
    } else {
        PagerViewerSettings(screenModel, rest = true)
    }
}

@Composable
private fun RotationChoice(screenModel: ReaderSettingsScreenModel) {
    val manga by screenModel.mangaFlow.collectAsState()
    val orientation = remember(manga) { ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt()) }
    ReaderChoice(
        stringResource(MR.strings.rotation_type),
        ReaderOrientation.entries.map { stringResource(it.stringRes) },
        ReaderOrientation.entries.indexOf(orientation),
        { screenModel.onChangeOrientation(ReaderOrientation.entries[it]) },
    )
}

@Composable
private fun PagerViewerSettings(screenModel: ReaderSettingsScreenModel, rest: Boolean = false) {
    if (!rest) {
        TsuzukiText(stringResource(MR.strings.pager_viewer), style = TsuzukiTheme.typography.headline)
    }

    val navigationModePager by screenModel.preferences.navigationModePager().collectAsState()
    val pagerNavInverted by screenModel.preferences.pagerNavInverted().collectAsState()
    TapZonesItems(
        selected = navigationModePager,
        onSelect = screenModel.preferences.navigationModePager()::set,
        invertMode = pagerNavInverted,
        onSelectInvertMode = screenModel.preferences.pagerNavInverted()::set,
        rest = rest,
    )

    val imageScaleType by screenModel.preferences.imageScaleType().collectAsState()
    if (!rest) {
        ReaderChoice(
            stringResource(MR.strings.pref_image_scale_type),
            ReaderPreferences.ImageScaleType.map { stringResource(it) },
            imageScaleType - 1,
            { screenModel.preferences.imageScaleType().set(it + 1) },
        )
    }

    val zoomStart by screenModel.preferences.zoomStart().collectAsState()
    ReaderChoice(
        stringResource(MR.strings.pref_zoom_start),
        ReaderPreferences.ZoomStart.map { stringResource(it) },
        zoomStart - 1,
        { screenModel.preferences.zoomStart().set(it + 1) },
    )

    // SY -->
    val pageLayout by screenModel.preferences.pageLayout().collectAsState()
    ReaderChoice(
        stringResource(SYMR.strings.page_layout),
        ReaderPreferences.PageLayouts.map { label ->
            stringResource(if (rest && label == SYMR.strings.automatic_orientation) MR.strings.tsuzuki_automatic else label)
        },
        pageLayout,
        screenModel.preferences.pageLayout()::set,
    )
    // SY <--

    // KMK -->
    ReaderSettingGroup {
        ReaderToggle(label = stringResource(KMR.strings.pref_viewer_nav_smaller_tap_zone), pref = screenModel.preferences.smallerTapZone())
        // KMK <--

        if (!rest) {
            ReaderToggle(label = stringResource(MR.strings.pref_crop_borders), pref = screenModel.preferences.cropBorders())
        }
    }

    // KMK -->
    if (imageScaleType in ReaderPreferences.zoomWideImagesAllowedList) {
        // KMK <--
        val landscapeZoom by screenModel.preferences.landscapeZoom().collectAsState()
        ReaderSettingGroup {
            ReaderToggle(label = stringResource(MR.strings.pref_landscape_zoom), pref = screenModel.preferences.landscapeZoom())
        }
        if (landscapeZoom) {
            val landscapeZoomType by screenModel.preferences.landscapeZoomType().collectAsState()
            ReaderChoice(
                stringResource(KMR.strings.pref_landscape_zoom_type),
                ReaderPreferences.LandscapeZoomScaleType.entries.map { stringResource(it.titleRes) },
                ReaderPreferences.LandscapeZoomScaleType.entries.indexOf(landscapeZoomType),
                { screenModel.preferences.landscapeZoomType().set(ReaderPreferences.LandscapeZoomScaleType.entries[it]) },
            )
        }
    }

    ReaderSettingGroup {
        ReaderToggle(label = stringResource(MR.strings.pref_navigate_pan), pref = screenModel.preferences.navigateToPan())

        ReaderToggle(label = stringResource(MR.strings.pref_dual_page_split), pref = screenModel.preferences.dualPageSplitPaged())

        val dualPageRotateToFit by screenModel.preferences.dualPageRotateToFit().collectAsState()
        ReaderToggle(label = stringResource(MR.strings.pref_page_rotate), pref = screenModel.preferences.dualPageRotateToFit())

        if (dualPageRotateToFit) {
            ReaderToggle(label = stringResource(MR.strings.pref_page_rotate_invert), pref = screenModel.preferences.dualPageRotateToFitInvert())
        }

        // SY -->
        ReaderToggle(label = stringResource(MR.strings.pref_page_transitions), pref = screenModel.preferences.pageTransitionsPager())

        ReaderToggle(label = stringResource(SYMR.strings.invert_double_pages), pref = screenModel.preferences.invertDoublePages())

        // KMK -->
        val pagedDisableZoomIn by screenModel.preferences.pagedDisableZoomIn().collectAsState()
        ReaderToggle(
            label = stringResource(KMR.strings.pref_paged_disable_zoom_in),
            pref = screenModel.preferences.pagedDisableZoomIn(),
        )
        if (!pagedDisableZoomIn) {
            ReaderToggle(label = stringResource(MR.strings.pref_double_tap_zoom), pref = screenModel.preferences.pagedDoubleTapZoomEnabled())
        }
        // KMK <--
    }

    val centerMarginType by screenModel.preferences.centerMarginType().collectAsState()
    ReaderChoice(
        stringResource(SYMR.strings.pref_center_margin),
        ReaderPreferences.CenterMarginTypes.map { stringResource(it) },
        centerMarginType,
        screenModel.preferences.centerMarginType()::set,
    )
    // SY <--
}

@Composable
private fun WebtoonViewerSettings(
    screenModel: ReaderSettingsScreenModel,
    // KMK -->
    readingMode: ReadingMode,
    // KMK <--
    rest: Boolean = false,
) {
    val numberFormat = remember { NumberFormat.getPercentInstance() }

    if (!rest) {
        TsuzukiText(stringResource(MR.strings.webtoon_viewer), style = TsuzukiTheme.typography.headline)
    }

    val navigationModeWebtoon by screenModel.preferences.navigationModeWebtoon().collectAsState()
    val webtoonNavInverted by screenModel.preferences.webtoonNavInverted().collectAsState()
    TapZonesItems(
        selected = navigationModeWebtoon,
        onSelect = screenModel.preferences.navigationModeWebtoon()::set,
        invertMode = webtoonNavInverted,
        onSelectInvertMode = screenModel.preferences.webtoonNavInverted()::set,
        rest = rest,
    )

    // KMK -->
    val webtoonScaleTypePref = screenModel.preferences.webtoonScaleType()
    val webtoonScaleType by webtoonScaleTypePref.collectAsState()
    val webtoonSmartScaleLongStripGap by screenModel.preferences.longStripGapSmartScale().collectAsState()
    if (readingMode != ReadingMode.CONTINUOUS_VERTICAL || webtoonSmartScaleLongStripGap) {
        ReaderChoice(
            stringResource(KMR.strings.pref_webtoon_scale_type),
            ReaderPreferences.WebtoonScaleType.entries.map { stringResource(it.titleRes) },
            ReaderPreferences.WebtoonScaleType.entries.indexOf(webtoonScaleType),
            { webtoonScaleTypePref.set(ReaderPreferences.WebtoonScaleType.entries[it]) },
        )
    }
    // KMK <--

    if (!rest) {
        val webtoonSidePadding by screenModel.preferences.webtoonSidePadding().collectAsState()
        ReaderSettingGroup {
            ReaderSettingSlider(
                value = webtoonSidePadding,
                valueRange = ReaderPreferences.let { it.WEBTOON_PADDING_MIN..it.WEBTOON_PADDING_MAX },
                label = stringResource(MR.strings.pref_webtoon_side_padding),
                valueString = numberFormat.format(webtoonSidePadding / 100f),
                onChange = { screenModel.preferences.webtoonSidePadding().set(it) },
            )
        }
    }

    // KMK -->
    ReaderSettingGroup {
        ReaderToggle(label = stringResource(KMR.strings.pref_viewer_nav_smaller_tap_zone), pref = screenModel.preferences.smallerTapZone())
        // KMK <--

        if (!rest) {
            ReaderToggle(label = stringResource(MR.strings.pref_crop_borders), pref = screenModel.preferences.cropBordersWebtoon())
        }

        // SY -->
        ReaderToggle(label = stringResource(SYMR.strings.pref_smooth_scroll), pref = screenModel.preferences.smoothAutoScroll())

        ReaderToggle(label = stringResource(MR.strings.pref_page_transitions), pref = screenModel.preferences.pageTransitionsWebtoon())
        // SY <--
    }

    ReaderSettingGroup {
        val dualPageSplitWebtoon by screenModel.preferences.dualPageSplitWebtoon().collectAsState()
        ReaderToggle(label = stringResource(MR.strings.pref_dual_page_split), pref = screenModel.preferences.dualPageSplitWebtoon())

        if (dualPageSplitWebtoon) {
            ReaderToggle(label = stringResource(MR.strings.pref_dual_page_invert), pref = screenModel.preferences.dualPageInvertWebtoon())
        }

        val dualPageRotateToFitWebtoon by screenModel.preferences.dualPageRotateToFitWebtoon().collectAsState()
        ReaderToggle(label = stringResource(MR.strings.pref_page_rotate), pref = screenModel.preferences.dualPageRotateToFitWebtoon())

        if (dualPageRotateToFitWebtoon) {
            ReaderToggle(label = stringResource(MR.strings.pref_page_rotate_invert), pref = screenModel.preferences.dualPageRotateToFitInvertWebtoon())
        }

        ReaderToggle(label = stringResource(MR.strings.pref_double_tap_zoom), pref = screenModel.preferences.webtoonDoubleTapZoomEnabled())
        // KMK -->
        ReaderToggle(label = stringResource(KMR.strings.pref_pinch_to_zoom), pref = screenModel.preferences.webtoonPinchToZoomEnabled())
        // KMK <--
        ReaderToggle(label = stringResource(MR.strings.pref_webtoon_disable_zoom_out), pref = screenModel.preferences.webtoonDisableZoomOut())
        ReaderToggle(label = stringResource(MR.strings.tsuzuki_split_tall_pages), pref = screenModel.preferences.splitTallPages())
    }
}

// SY -->
@Composable
private fun WebtoonWithGapsViewerSettings(screenModel: ReaderSettingsScreenModel, rest: Boolean = false) {
    if (!rest) {
        TsuzukiText(stringResource(MR.strings.vertical_plus_viewer), style = TsuzukiTheme.typography.headline)
    }

    ReaderSettingGroup {
        if (!rest) {
            ReaderToggle(label = stringResource(MR.strings.pref_crop_borders), pref = screenModel.preferences.cropBordersContinuousVertical())
        }
        ReaderToggle(label = stringResource(KMR.strings.pref_smart_scale_long_strip_gap), pref = screenModel.preferences.longStripGapSmartScale())
    }
}
// SY <--

@Composable
private fun TapZonesItems(
    selected: Int,
    onSelect: (Int) -> Unit,
    invertMode: ReaderPreferences.TappingInvertMode,
    onSelectInvertMode: (ReaderPreferences.TappingInvertMode) -> Unit,
    rest: Boolean,
) {
    if (!rest) {
        ReaderChoice(
            stringResource(MR.strings.pref_viewer_nav),
            ReaderPreferences.TapZones.map { stringResource(it) },
            selected,
            onSelect,
        )
    }

    if (selected != 5) {
        ReaderChoice(
            stringResource(MR.strings.pref_read_with_tapping_inverted),
            ReaderPreferences.TappingInvertMode.entries.map { stringResource(it.titleRes) },
            ReaderPreferences.TappingInvertMode.entries.indexOf(invertMode),
            { onSelectInvertMode(ReaderPreferences.TappingInvertMode.entries[it]) },
        )
    }
}
