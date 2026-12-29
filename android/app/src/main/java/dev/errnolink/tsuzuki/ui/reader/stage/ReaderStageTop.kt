package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.readerMenuAction
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Around the buttons of the top line, inside the height it reports. */
internal val StageTopPadding = 6.dp

/** The way back, where you are, and a menu for what is needed rarely. */
@Composable
internal fun BoxScope.StageTopLine(
    stage: ReaderStageState,
    glass: GlassContext?,
    title: String?,
    chapter: AnnotatedString,
    more: List<ContextMenuAction>,
    /** What a card beside the page takes from this line. */
    cardRoom: Dp,
    onBack: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .absolutePadding(right = cardRoom.coerceAtLeast(0.dp))
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .onGloballyPositioned {
                stage.topLineAt = it.boundsInWindow()
                stage.topEdge = stage.topLineAt.bottom
            }
            .arriving(stage, -24f)
            .padding(horizontal = 14.dp, vertical = StageTopPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GlassSurface(glass, shape = CircleShape) {
            TopButton(stringResource(MR.strings.tsuzuki_back), MaterialSymbols.Back, stage.open, onBack)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            TsuzukiText(title.orEmpty(), style = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
            TsuzukiText(chapter, style = TsuzukiTheme.typography.caption1, color = TsuzukiTheme.colors.secondary, maxLines = 1)
        }
        GlassSurface(glass, shape = CircleShape) {
            TopButton(stringResource(MR.strings.label_more), MaterialSymbols.More, stage.open) { menu = true }
            Box(Modifier.size(48.dp)) {
                GlassMenu(menu && stage.open, stringResource(MR.strings.tsuzuki_reading_actions), more) { menu = false }
            }
        }
    }
}

@Composable
private fun TopButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(StageIcon), tint = TsuzukiTheme.colors.text)
    }
}

/** What has no button of its own: the stage's rarer tools first, then the rest. */
@Composable
internal fun stageMenu(others: List<ContextMenuAction>, onOverview: () -> Unit, onLight: () -> Unit, onCapture: () -> Unit): List<ContextMenuAction> = buildList {
    add(readerMenuAction(stringResource(MR.strings.tsuzuki_reader_overview), MaterialSymbols.GridView, onOverview, StageToolGroup))
    add(readerMenuAction(stringResource(MR.strings.tsuzuki_reader_lighting), MaterialSymbols.LightMode, onLight, StageToolGroup))
    add(readerMenuAction(stringResource(MR.strings.tsuzuki_reader_capture), MaterialSymbols.Screenshot, onCapture, StageToolGroup))
    addAll(others)
}

private const val StageToolGroup = -1
