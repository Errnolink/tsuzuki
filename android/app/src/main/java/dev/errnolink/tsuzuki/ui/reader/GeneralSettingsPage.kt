package dev.errnolink.tsuzuki.ui.reader

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.util.system.hasDisplayCutout
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

internal val themes = listOf(
    MR.strings.black_background to 1,
    MR.strings.gray_background to 2,
    MR.strings.white_background to 0,
    MR.strings.automatic_background to 3,
)

internal val flashColors = listOf(
    MR.strings.pref_flash_style_black to ReaderPreferences.FlashColor.BLACK,
    MR.strings.pref_flash_style_white to ReaderPreferences.FlashColor.WHITE,
    MR.strings.pref_flash_style_white_black to ReaderPreferences.FlashColor.WHITE_BLACK,
)

@Composable
internal fun GeneralPage(screenModel: ReaderSettingsScreenModel) {
    val readerTheme by screenModel.preferences.readerTheme().collectAsState()


    val flashPageState by screenModel.preferences.flashOnPageChange().collectAsState()

    val flashMillisPref = screenModel.preferences.flashDurationMillis()
    val flashMillis by flashMillisPref.collectAsState()

    val flashIntervalPref = screenModel.preferences.flashPageInterval()
    val flashInterval by flashIntervalPref.collectAsState()

    val flashColorPref = screenModel.preferences.flashColor()
    val flashColor by flashColorPref.collectAsState()

    ReaderChoice(
        stringResource(MR.strings.pref_reader_theme),
        themes.map { stringResource(it.first) },
        themes.indexOfFirst { it.second == readerTheme },
        { screenModel.preferences.readerTheme().set(themes[it].second) },
    )

    val progressLinePref = screenModel.preferences.progressLine()
    val progressLine by progressLinePref.collectAsState()
    ReaderChoice(
        stringResource(MR.strings.pref_progress_line),
        ReaderPreferences.ProgressLine.entries.map { stringResource(it.titleRes) },
        progressLine.ordinal,
        { progressLinePref.set(ReaderPreferences.ProgressLine.entries[it]) },
    )

    ReaderSettingGroup {
        ReaderToggle(label = stringResource(MR.strings.pref_show_page_number), pref = screenModel.preferences.showPageNumber())

        // SY -->
        val forceHorizontalSeekbar by screenModel.preferences.forceHorizontalSeekbar().collectAsState()
        ReaderToggle(label = stringResource(SYMR.strings.pref_force_horz_seekbar), pref = screenModel.preferences.forceHorizontalSeekbar())

        if (!forceHorizontalSeekbar) {
            ReaderToggle(label = stringResource(SYMR.strings.pref_show_vert_seekbar_landscape), pref = screenModel.preferences.landscapeVerticalSeekbar())

            ReaderToggle(label = stringResource(SYMR.strings.pref_left_handed_vertical_seekbar), pref = screenModel.preferences.leftVerticalSeekbar())
        }
        // SY <--

        ReaderToggle(label = stringResource(MR.strings.pref_fullscreen), pref = screenModel.preferences.fullscreen())

        val isFullscreen by screenModel.preferences.fullscreen().collectAsState()
        if (LocalActivity.current?.hasDisplayCutout() == true && isFullscreen) {
            ReaderToggle(label = stringResource(MR.strings.pref_cutout_short), pref = screenModel.preferences.drawUnderCutout())
        }

        ReaderToggle(label = stringResource(MR.strings.pref_keep_screen_on), pref = screenModel.preferences.keepScreenOn())

        ReaderToggle(label = stringResource(MR.strings.pref_read_with_long_tap), pref = screenModel.preferences.readWithLongTap())

        ReaderToggle(label = stringResource(MR.strings.pref_always_show_chapter_transition), pref = screenModel.preferences.alwaysShowChapterTransition())

        ReaderToggle(label = stringResource(MR.strings.tsuzuki_eink_16bit), pref = screenModel.preferences.eInkMode())
    }

    ReaderSettingGroup {
        ReaderToggle(label = stringResource(MR.strings.pref_flash_page), pref = screenModel.preferences.flashOnPageChange())

        if (flashPageState) {
            ReaderSettingSlider(
                value = flashMillis / ReaderPreferences.MILLI_CONVERSION,
                valueRange = 1..15,
                label = stringResource(MR.strings.pref_flash_duration),
                valueString = stringResource(MR.strings.pref_flash_duration_summary, flashMillis),
                onChange = { flashMillisPref.set(it * ReaderPreferences.MILLI_CONVERSION) },
            )
            ReaderSettingSlider(
                value = flashInterval,
                valueRange = 1..10,
                label = stringResource(MR.strings.pref_flash_page_interval),
                valueString = pluralStringResource(MR.plurals.pref_pages, flashInterval, flashInterval),
                onChange = { flashIntervalPref.set(it) },
            )
        }
    }

    if (flashPageState) {
        ReaderChoice(
            stringResource(MR.strings.pref_flash_with),
            flashColors.map { stringResource(it.first) },
            flashColors.indexOfFirst { it.second == flashColor },
            { flashColorPref.set(flashColors[it].second) },
        )
    }

    // SY -->
    ReaderSettingGroup {
        ReaderToggle(label = stringResource(SYMR.strings.auto_webtoon_mode), pref = screenModel.preferences.useAutoWebtoon())
    }
    // SY <--

}
