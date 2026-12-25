package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.Crop
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.tachiyomi.ui.reader.setting.ReaderBottomButton
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** The menu of rarer actions. */
@Composable
fun rememberReaderMenuActions(
    menu: ReaderBarsMenu,
    actions: ReaderBarsActions,
): List<ContextMenuAction> {
    val labels = ReaderMenuWords(
        readingMode = stringResource(MR.strings.viewer),
        orientation = stringResource(MR.strings.rotation_type),
        openInWebView = stringResource(MR.strings.action_open_in_web_view),
        openInBrowser = stringResource(MR.strings.action_open_in_browser),
        share = stringResource(MR.strings.action_share),
        keepPageBorders = stringResource(MR.strings.tsuzuki_keep_page_borders),
        cropPageBorders = stringResource(MR.strings.tsuzuki_crop_page_borders),
        pageLayout = stringResource(MR.strings.tsuzuki_page_layout),
        shiftDoublePages = stringResource(MR.strings.tsuzuki_shift_double_pages),
    )
    return remember(menu, actions, labels) {
        buildList {
            fun shown(button: ReaderBottomButton) = button.isIn(menu.buttons)
            if (shown(ReaderBottomButton.ReadingMode)) add(readerMenuAction(labels.readingMode, MaterialSymbols.MenuBook, actions.openReadingMode, group = MenuLayoutGroup))
            if (shown(ReaderBottomButton.Rotation)) add(readerMenuAction(labels.orientation, MaterialSymbols.ScreenRotation, actions.openOrientation, group = MenuLayoutGroup))
            if (menu.onWeb) {
                if (shown(ReaderBottomButton.WebView)) add(readerMenuAction(labels.openInWebView, MaterialSymbols.Language, actions.openInWebView))
                if (shown(ReaderBottomButton.Browser)) add(readerMenuAction(labels.openInBrowser, MaterialSymbols.OpenInBrowser, actions.openInBrowser))
                if (shown(ReaderBottomButton.Share)) add(readerMenuAction(labels.share, MaterialSymbols.Share, actions.share))
            }
            val cropButton = when (menu.mode) {
                ReadingMode.WEBTOON -> ReaderBottomButton.CropBordersWebtoon
                ReadingMode.CONTINUOUS_VERTICAL -> ReaderBottomButton.CropBordersContinuesVertical
                else -> ReaderBottomButton.CropBordersPager
            }
            if (shown(cropButton)) add(readerMenuAction(if (menu.cropEnabled) labels.keepPageBorders else labels.cropPageBorders, MaterialSymbols.Crop, actions.toggleCrop))
            if (!menu.splitsDoublePages && shown(ReaderBottomButton.PageLayout) && ReadingMode.isPagerType(menu.mode.flagValue)) {
                add(readerMenuAction(labels.pageLayout, MaterialSymbols.TwoPager, actions.changePageLayout))
            }
            if (menu.doublePages) add(readerMenuAction(labels.shiftDoublePages, MaterialSymbols.SwapHoriz, actions.shiftDoublePages))
        }
    }
}

@Immutable
private data class ReaderMenuWords(
    val readingMode: String,
    val orientation: String,
    val openInWebView: String,
    val openInBrowser: String,
    val share: String,
    val keepPageBorders: String,
    val cropPageBorders: String,
    val pageLayout: String,
    val shiftDoublePages: String,
)

internal const val MenuLayoutGroup = 1

internal fun readerMenuAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    group: Int = 0,
) = ContextMenuAction(
    label,
    icon = { Icon(icon, null, tint = TsuzukiTheme.colors.text) },
    group = group,
    onClick = onClick,
)

