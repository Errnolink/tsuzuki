package dev.errnolink.tsuzuki.ui.browse

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.User
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.selectionFill
import dev.errnolink.tsuzuki.ui.details.gallery.Fact
import dev.errnolink.tsuzuki.ui.details.gallery.GalleryKind
import dev.errnolink.tsuzuki.ui.details.gallery.GalleryRating
import dev.errnolink.tsuzuki.ui.details.gallery.languageName
import dev.errnolink.tsuzuki.ui.shell.ShellCover
import dev.errnolink.tsuzuki.ui.shell.SkeletonLine
import eu.kanade.presentation.util.relativeTimeSpanString
import exh.metadata.metadata.EHentaiSearchMetadata
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** A gallery in a list of the site, with the facts that came along with the list. The idea is TachiyomiSY's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GalleryRow(
    manga: Manga,
    gallery: EHentaiSearchMetadata?,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val title = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold)
    val small = TsuzukiTheme.typography.footnote
    val inLibrary = stringResource(MR.strings.in_library)
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(TsuzukiCorners.field))
            .selectionFill(selected)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(if (manga.favorite) Modifier.semantics { stateDescription = inLibrary } else Modifier),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (selecting) SelectionMark(selected, Modifier.size(24.dp).align(Alignment.CenterVertically))
        ShellCover(manga.asMangaCover(), manga.title, Modifier.width(CoverWidth).alpha(if (manga.favorite) 0.45f else 1f), hero = false)
        Column(Modifier.weight(1f).heightIn(min = CoverWidth * 1.5f), verticalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TsuzukiText(manga.title, style = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                (gallery?.makers ?: manga.author ?: manga.artist)?.takeIf { it.isNotBlank() }?.let { Fact(it, small, color = colors.secondary) }
                gallery?.uploader?.let { Fact(it, small, TsuzukiIcons.User, stringResource(SYMR.strings.uploader), color = colors.secondary) }
            }
            if (gallery != null) {
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        gallery.genre?.let { GalleryKind(it, small) }
                        gallery.languageName?.let { Fact(it, small, color = colors.secondary) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        gallery.averageRating?.let { GalleryRating(it, small.copy(fontWeight = FontWeight.SemiBold), digits = 1) }
                        gallery.length?.let { Fact(pluralStringResource(SYMR.plurals.num_pages, it, it), small, color = colors.secondary) }
                        gallery.datePosted?.let { Fact(relativeTimeSpanString(it), small, color = colors.secondary) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GalleryRowSkeleton(index: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Skeleton(Modifier.width(CoverWidth).aspectRatio(2f / 3f), shape = coverShape())
        Column(Modifier.weight(1f).heightIn(min = CoverWidth * 1.5f), verticalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SkeletonLine(0.65f + index % 3 * 0.1f, 14.dp)
                SkeletonLine(0.4f, 11.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SkeletonLine(0.45f, 11.dp)
                SkeletonLine(0.6f, 11.dp)
            }
        }
    }
}

/** A list names the artist only among the tags, and the circle where there is no artist. */
private val EHentaiSearchMetadata.makers: String?
    get() = listOf("artist", "group").firstNotNullOfOrNull { kind ->
        tags.filter { it.namespace == kind }.joinToString { tag -> tag.name.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } }.ifEmpty { null }
    }

private val CoverWidth = 88.dp
