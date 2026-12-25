package dev.errnolink.tsuzuki.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GroupSurface
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.LocalSwitchScale
import dev.errnolink.tsuzuki.designsystem.SegmentedControl
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.stage.InStageCard
import dev.errnolink.tsuzuki.ui.reader.stage.LocalCardInset
import dev.errnolink.tsuzuki.ui.reader.stage.StageCard
import dev.errnolink.tsuzuki.ui.reader.stage.StageIcon
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import exh.util.defaultReaderType
import exh.util.mangaType
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

private enum class SheetPage { Main, Light, More }

internal const val ReadingSheetTag = "reading sheet"

private const val SmallSwitch = 0.82f

/**
 * Pages or a long strip first, then only what fits that choice. Light and colour and the rarer
 * options are one level down. The page itself stays in sight above.
 */
@Composable
internal fun ReadingSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    onShowMenus: () -> Unit,
    screenModel: ReaderSettingsScreenModel,
) {
    val source = LocalReaderMorphSources.current ?: return
    var page by rememberSaveable { mutableStateOf(SheetPage.Main) }
    // On again each time the sheet opens: nothing here reaches other series unless it is switched off first.
    var onlyHere by rememberSaveable { mutableStateOf(true) }
    // A turned screen shows the open sheet again; that is not opening it.
    var wasVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible && !wasVisible) {
            page = SheetPage.Main
            onlyHere = true
            onShowMenus()
        }
        wasVisible = visible
    }
    val stillOpen by rememberUpdatedState(visible)
    InStageCard(
        StageCard.Settings,
        visible = visible,
        onDismissRequest = {
            onDismissRequest()
            onShowMenus()
        },
        ahead = true,
    ) {
        BackHandler(visible && page != SheetPage.Main) { page = SheetPage.Main }
        val way = rememberReadingWay(screenModel)
        // A page one level down is never taller than the first. A shorter one gives its room to the reader's page above.
        var tallest by remember { mutableIntStateOf(0) }
        val room = with(LocalDensity.current) { tallest.toDp() }.let { if (it > 0.dp) it else Dp.Unspecified }
        source.sheet.Glide(TsuzukiTheme.motion.reduced)
        DisposableEffect(source) {
            onDispose {
                source.sheet.leave()
                // Taken apart while it is open, as on a turned screen, it comes back on the same page.
                if (!stillOpen) page = SheetPage.Main
            }
        }
        CompositionLocalProvider(LocalSwitchScale provides SmallSwitch) {
            Box(Modifier.testTag(ReadingSheetTag).inRoom(source.sheet, page, glides = page != SheetPage.Main)) { when (page) {
                SheetPage.Main -> SheetColumn(Modifier.onSizeChanged { tallest = it.height }) { MainPage(screenModel, way, onlyHere, { onlyHere = it }) { page = it } }
                SheetPage.Light -> SubPage(stringResource(MR.strings.tsuzuki_reading_light), room, { page = SheetPage.Main }) {
                    ReaderSettingRows { ColorFilterPage(screenModel) }
                }
                SheetPage.More -> SubPage(stringResource(MR.strings.tsuzuki_reading_more), room, { page = SheetPage.Main }) {
                    ReaderSettingRows { RestOfReadingOptions(screenModel, way.mode) }
                    ReaderSettingRows { GeneralPage(screenModel) }
                }
            } }
        }
    }
}

@Composable
private fun SheetColumn(modifier: Modifier = Modifier, top: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, top = top, end = 16.dp, bottom = 16.dp + LocalCardInset.current),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun SubPage(title: String, maxHeight: Dp, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
        // The tip of the arrow stands over the first letter of the rows; its touch area reaches further on every side.
        Row(Modifier.padding(start = 13.dp, top = 6.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = null, role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                TsuzukiIcon(MaterialSymbols.Back, stringResource(MR.strings.tsuzuki_back), Modifier.size(StageIcon), tint = TsuzukiTheme.colors.text)
            }
            TsuzukiText(title, Modifier.semantics { heading() }, TsuzukiTheme.typography.headline.copy(fontWeight = FontWeight.Bold))
        }
        SheetColumn(top = 6.dp, content = content)
    }
}

@Composable
private fun ColumnScope.MainPage(
    screenModel: ReaderSettingsScreenModel,
    way: ReadingWay,
    onlyHere: Boolean,
    onOnlyHereChange: (Boolean) -> Unit,
    open: (SheetPage) -> Unit,
) {
    val preferences = screenModel.preferences
    val pick: (ReadingMode) -> Unit = { mode ->
        if (mode != way.mode) {
            if (way.keepsHere(onlyHere)) {
                onOnlyHereChange(true)
                screenModel.onChangeReadingMode(mode)
            } else {
                preferences.defaultReadingMode().set(mode.flagValue)
            }
        }
    }
    SegmentedControl(
        listOf(stringResource(MR.strings.tsuzuki_reading_pages), stringResource(MR.strings.tsuzuki_reading_strip)),
        if (way.strip) 1 else 0,
        { pick(way.turnedTo(strip = it == 1)) },
    )
    AnimatedVisibility(!way.strip) {
        val ways = listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.LEFT_TO_RIGHT, ReadingMode.VERTICAL)
        DirectionGroup(
            listOf(
                Direction(stringResource(MR.strings.tsuzuki_reading_rtl), MaterialSymbols.ArrowLeft),
                Direction(stringResource(MR.strings.tsuzuki_reading_ltr), MaterialSymbols.ArrowRight),
                Direction(stringResource(MR.strings.tsuzuki_reading_down), MaterialSymbols.ArrowDown),
            ),
            ways.indexOf(way.mode),
        ) { pick(ways[it]) }
    }
    GroupSurface {
        if (way.strip) {
            GroupedRow(
                stringResource(MR.strings.tsuzuki_reading_gaps),
                checked = way.gaps,
                onCheckedChange = { pick(if (it) ReadingMode.CONTINUOUS_VERTICAL else ReadingMode.WEBTOON) },
            )
            SideMargins(preferences)
        } else {
            val fit by preferences.imageScaleType().collectAsState()
            ReaderChoiceRow(
                stringResource(MR.strings.tsuzuki_reading_fit),
                ReaderPreferences.ImageScaleType.map { stringResource(it) },
                fit - 1,
                { preferences.imageScaleType().set(it + 1) },
            )
        }
        ReaderToggle(
            stringResource(MR.strings.pref_crop_borders),
            when {
                way.gaps -> preferences.cropBordersContinuousVertical()
                way.strip -> preferences.cropBordersWebtoon()
                else -> preferences.cropBorders()
            },
        )
        val zones = if (way.strip) preferences.navigationModeWebtoon() else preferences.navigationModePager()
        val zone by zones.collectAsState()
        ReaderChoiceRow(stringResource(MR.strings.pref_viewer_nav), ReaderPreferences.TapZones.map { stringResource(it) }, zone, zones::set)
        GroupedRow(
            stringResource(MR.strings.tsuzuki_reading_light),
            value = stringResource(if (lightChanged(preferences)) MR.strings.tsuzuki_reading_light_changed else MR.strings.tsuzuki_reading_light_normal),
            chevron = true,
            onClick = { open(SheetPage.Light) },
        )
        GroupedRow(stringResource(MR.strings.tsuzuki_reading_more), chevron = true, onClick = { open(SheetPage.More) })
    }
    GroupSurface {
        GroupedRow(
            stringResource(MR.strings.tsuzuki_reading_only_here),
            subtitle = stringResource(MR.strings.tsuzuki_reading_only_here_about),
            checked = onlyHere,
            // Off, the series goes back to reading like the others, and the next choice is for all of them.
            onCheckedChange = {
                onOnlyHereChange(it)
                val own = if (it) way.mode else ReadingMode.DEFAULT
                if (own != way.own) screenModel.onChangeReadingMode(own)
            },
        )
    }
}

/** The value, and the slider under it once it is asked for. */
@Composable
private fun SideMargins(preferences: ReaderPreferences) {
    val margin by preferences.webtoonSidePadding().collectAsState()
    var open by remember { mutableStateOf(false) }
    val percent = remember { NumberFormat.getPercentInstance() }
    val label = stringResource(MR.strings.tsuzuki_reading_margins)
    Column {
        GroupedRow(
            label,
            value = if (margin == 0) stringResource(MR.strings.none) else percent.format(margin / 100f),
            onClick = { open = !open },
        )
        AnimatedVisibility(open) {
            Box(Modifier.padding(horizontal = 8.dp)) {
                ReaderSlider(
                    margin,
                    ReaderPreferences.WEBTOON_PADDING_MIN..ReaderPreferences.WEBTOON_PADDING_MAX,
                    { preferences.webtoonSidePadding().set(it) },
                    label = label,
                    onPreview = { it?.let { value -> preferences.webtoonSidePadding().set(value) } },
                )
            }
        }
    }
}

@Composable
private fun lightChanged(preferences: ReaderPreferences): Boolean =
    listOf(preferences.customBrightness(), preferences.colorFilter(), preferences.grayscale(), preferences.invertedColors())
        .map { it.collectAsState().value }
        .any { it }

@Composable
private fun rememberReadingWay(screenModel: ReaderSettingsScreenModel): ReadingWay {
    // The frame that brings a new viewer is long enough without the new rows of the sheet, so these come right after it.
    val manga by produceState(screenModel.mangaFlow.value, screenModel) {
        screenModel.mangaFlow.collect {
            if (value != null && it?.viewerFlags != value?.viewerFlags) repeat(2) { withFrameNanos {} }
            value = it
        }
    }
    val shared by screenModel.preferences.defaultReadingMode().collectAsState()
    val detects by screenModel.preferences.useAutoWebtoon().collectAsState()
    return remember(manga, shared, detects) {
        ReadingWay(
            own = ReadingMode.fromPreference(manga?.readingMode?.toInt()),
            detected = manga?.takeIf { detects }?.let { it.defaultReaderType(it.mangaType()) }?.let(ReadingMode::fromPreference),
            shared = ReadingMode.fromPreference(shared),
        )
    }
}
