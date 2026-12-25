package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.pressScale
import dev.errnolink.tsuzuki.ui.shell.CoverTile
import eu.kanade.tachiyomi.ui.manga.RelatedManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover

private val RelatedWidth = 92.dp

/** Related titles as covers that start on the page's own text edge. */
@Composable
internal fun RelatedTitlesRow(
    related: List<RelatedManga>,
    getManga: @Composable (Manga) -> State<Manga>,
    onMangaClick: (Manga) -> Unit,
    onMangaLongClick: (Manga) -> Unit,
    /** The width they stand in, where three of them should fill it. */
    paneWidth: Dp? = null,
) {
    val titles = remember(related) { related.filterIsInstance<RelatedManga.Success>().flatMap { it.mangaList } }
    val loading = related.any { it is RelatedManga.Loading }
    // The words under a cover need more width as they grow.
    val gap = TsuzukiLayout.gridColumnGap
    val least = RelatedWidth * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    val width = if (paneWidth == null) least else maxOf(least, (paneWidth - TsuzukiTheme.spacing.gutter * 2 - gap * 2) / 3)
    LazyRow(
        contentPadding = PaddingValues(horizontal = TsuzukiTheme.spacing.gutter, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(titles, key = { "related-row-${it.id}" }) {
            val manga by getManga(it)
            val interaction = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .width(width)
                    .pressScale(interaction)
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = { onMangaClick(manga) },
                        onLongClick = { onMangaLongClick(manga) },
                    ),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                CoverTile(manga.asMangaCover(), manga.title, Modifier.fillMaxWidth().aspectRatio(2f / 3f), inLibraryCheck = manga.favorite)
                TsuzukiText(
                    manga.title,
                    Modifier.fillMaxWidth(),
                    TsuzukiTheme.typography.caption1.copy(hyphens = Hyphens.Auto),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (loading) item { Skeleton(Modifier.width(width).aspectRatio(2f / 3f), shape = coverShape()) }
    }
}
