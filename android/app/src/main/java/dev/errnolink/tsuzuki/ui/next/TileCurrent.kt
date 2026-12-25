package dev.errnolink.tsuzuki.ui.next

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ContinueButton
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.reader.readerOrigin
import dev.errnolink.tsuzuki.ui.library.LibraryTileBadgeKind
import dev.errnolink.tsuzuki.ui.library.LibraryTileBadges
import dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays
import dev.errnolink.tsuzuki.ui.library.heroTapSeed
import dev.errnolink.tsuzuki.ui.library.libraryBadgeWords
import dev.errnolink.tsuzuki.ui.library.resolvedBadges
import dev.errnolink.tsuzuki.ui.shell.CoverChoice
import dev.errnolink.tsuzuki.ui.shell.ShellCover
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun TileCurrent(
    manga: Manga,
    progress: NextTileProgress,
    overlays: LibraryTileOverlays,
    badges: LibraryTileBadges,
    selected: Boolean,
    onResume: (() -> Unit)?,
    modifier: Modifier = Modifier,
    showText: Boolean = true,
    progressRing: Boolean = true,
    selectionMode: Boolean = false,
) {
    val cover = coverShape()
    val joins = !badges.separatePlay
    val mark = tileUnread(overlays, badges)
    // On a wide page the tiles of a row are one height, so the covers stand on one ground and the grid keeps its rows.
    val ground = LocalTileGround.current.takeIf { showText }
    Column(modifier) {
        Box(if (ground != null) Modifier.onGround(ground) else Modifier) {
            Box(Modifier.clip(cover)) {
                ShellCover(manga.asMangaCover(), manga.title, Modifier.fillMaxWidth(), tapSeed = overlays.heroTapSeed())
                // The joined button needs the whole bottom edge of a narrow cover, so the pills go above it.
                if (!showText) {
                    TileBadgePills(
                        overlays, badges,
                        Modifier.align(if (joins) Alignment.TopEnd else Alignment.BottomStart).padding(6.dp),
                        if (joins) Alignment.End else Alignment.Start,
                    )
                }
                // The unread marks and the play button are away while covers are chosen.
                if (badges.continueButton && onResume != null && !joins && !selectionMode) {
                    ContinueButton(
                        progress = if (progressRing) overlays.continueProgress else null,
                        onClick = onResume,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp).readerOrigin(),
                        onImage = true,
                        contentDescription = stringResource(MR.strings.tsuzuki_resume_next_chapter),
                    )
                }
                CoverChoice(selectionMode, selected, cover)
            }
            // Outside the clip above: a notch also takes away the rounded corner of the cover.
            if (mark != null && !selectionMode) {
                Box(Modifier.matchParentSize()) {
                    if (mark.joined) {
                        JoinedUnreadButton(mark, onResume, Modifier.align(Alignment.BottomEnd))
                    } else if (mark.count != null) {
                        UnreadCornerTab(mark.count, Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        }
        if (showText) TileWords(manga.title, progress.caption, overlays, badges, level = ground != null)
    }
}

/** The height in pixels that the covers of a grid get, so that each stands on the ground of its row; null leaves each its own. */
internal val LocalTileGround = compositionLocalOf<Int?> { null }

/** A cover lower than most stands at the foot of their height. */
private fun Modifier.onGround(ground: Int): Modifier = layout { measurable, constraints ->
    val cover = measurable.measure(constraints)
    val height = maxOf(cover.height, ground)
    layout(cover.width, height) { cover.place(0, height - cover.height) }
}

@Composable
private fun TileWords(
    title: String,
    caption: String,
    overlays: LibraryTileOverlays,
    badges: LibraryTileBadges,
    level: Boolean,
) {
    val type = TsuzukiTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // As if every name had two lines.
    val room = if (!level) 0.dp else remember(type, density) {
        val name = measurer.measure("A\nA", type.footnote.copy(fontWeight = FontWeight.SemiBold)).size.height
        val line = measurer.measure("A", type.caption2).size.height
        // Captions may have a second source/badge line. Reserve it for every tile so a taller tile cannot push a later row down a lane.
        with(density) { (name + line * 2 + 2.dp.roundToPx()).toDp() }
    }
    Column(
        Modifier.padding(top = 5.dp, bottom = TsuzukiLayout.gridWordsGap).heightIn(min = room),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        TsuzukiText(title, style = type.footnote.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
        TileCaption(caption, overlays, badges)
    }
}

/** The quiet line: how far you are, then where the title comes from. None of it sits on the cover. */
@Composable
private fun TileCaption(caption: String, overlays: LibraryTileOverlays, badges: LibraryTileBadges) {
    val type = TsuzukiTheme.typography
    val colors = TsuzukiTheme.colors
    val words = libraryBadgeWords()
    val extras = overlays.resolvedBadges(badges, words.localLabel).filterNot { it.kind == LibraryTileBadgeKind.Unread }
    val flags = extras.filter { it.kind == LibraryTileBadgeKind.Language && it.languageIcon }
    val rest = (extras - flags.toSet()).map { if (it.kind == LibraryTileBadgeKind.Download) "\u2193\u2009${it.label}" else it.label }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        TsuzukiText(caption, Modifier.weight(1f, fill = false), type.caption2, colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        flags.forEach { TileFlag(it, overlays) }
    }
    // The source gets a line of its own: beside the count there is never room for its whole name.
    if (rest.isNotEmpty()) {
        TsuzukiText(rest.joinToString(" \u00b7 "), Modifier, type.caption2, colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
