package dev.errnolink.tsuzuki.ui.details.gallery

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Size
import dev.errnolink.tsuzuki.designsystem.SectionHeader
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.domain.newestVersion
import dev.errnolink.tsuzuki.ehentai.EhThumbnail
import dev.errnolink.tsuzuki.ui.reader.overview.PageGapX
import dev.errnolink.tsuzuki.ui.reader.overview.PageTile
import dev.errnolink.tsuzuki.ui.reader.overview.PageTiles
import dev.errnolink.tsuzuki.ui.reader.overview.TileCorner
import dev.errnolink.tsuzuki.ui.reader.overview.pageColumns
import dev.errnolink.tsuzuki.ui.reader.overview.pageTileHeight
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.all.EHentai
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** The pages of a gallery's newest version, which holds those of all others. */
@Stable
internal class GalleryPages(private val source: EHentai, val chapter: Chapter) {
    /** Null until the site or this device said it. */
    var total by mutableStateOf<Int?>(null)
        private set
    var failure by mutableStateOf<Throwable?>(null)
        private set

    fun thumbnail(index: Int) = EhThumbnail(source, chapter.url, index + 1)

    fun shape(index: Int): Float? = source.knownThumbnail(chapter.url, index + 1)?.shape

    suspend fun load() {
        if (total != null) return
        failure = null
        try {
            total = withIOContext { source.pageCount(chapter.url) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "No thumbnails for ${chapter.url}" }
            failure = e
        }
    }
}

/** What a tap in the previews or on the uploader leads to. */
@Immutable
class GalleryPageActions(
    val onPage: (chapter: Chapter, page: Int) -> Unit,
    val onAll: (chapter: Chapter) -> Unit,
    val onUploader: (name: String) -> Unit,
)

/** Null for every title that is no gallery of a built-in E-Hentai source. */
@Composable
internal fun rememberGalleryPages(source: Source, chapters: List<Chapter>): GalleryPages? {
    val gallery = source as? EHentai ?: return null
    val newest = remember(chapters) { chapters.newestVersion() } ?: return null
    return remember(gallery, newest.id, newest.url) { GalleryPages(gallery, newest) }
}

/** The first pages of a gallery in one row. Its site is asked only once this is on screen. */
@Composable
internal fun GalleryPagesRow(pages: GalleryPages, actions: GalleryPageActions, refreshing: Boolean, modifier: Modifier = Modifier) {
    // The details that are on their way bring the first thumbnails along
    LaunchedEffect(pages, refreshing) { if (!refreshing) pages.load() }
    val gutter = TsuzukiTheme.spacing.gutter
    Column(modifier) {
        SectionHeader(
            stringResource(MR.strings.tsuzuki_reading_pages),
            Modifier.fillMaxWidth().clickable { actions.onAll(pages.chapter) }
                .padding(start = gutter, end = gutter, top = 22.dp, bottom = 6.dp),
            titleStyle = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
            titleColor = TsuzukiTheme.colors.text,
            onAction = { actions.onAll(pages.chapter) },
            actionChevron = true,
        )
        LazyRow(
            flingBehavior = tsuzukiFlingBehavior(),
            contentPadding = PaddingValues(horizontal = gutter, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(PageGapX),
        ) {
            val total = pages.total
            items(total ?: WaitingTiles, key = { it }) { index ->
                val tile = Modifier.width(RowTile)
                if (total == null) {
                    Skeleton(tile.height(pageTileHeight(RowTile)), shape = RoundedCornerShape(TileCorner))
                } else {
                    GalleryTile(pages, index, { actions.onPage(pages.chapter, index) }, tile)
                }
            }
        }
    }
}

/** All pages of a gallery, in the grid of the reader's overview. */
@Composable
internal fun GalleryPagesGrid(
    pages: GalleryPages,
    total: Int,
    onPage: (Int) -> Unit,
    padding: PaddingValues,
    state: LazyGridState = rememberLazyGridState(),
) {
    BoxWithConstraints {
        val wide = maxWidth >= 600.dp && maxHeight >= 480.dp
        val gutter = TsuzukiTheme.spacing.gutter
        PageTiles(
            total,
            pageColumns(maxWidth - gutter * 2, if (wide) 152.dp else RowTile),
            PaddingValues(start = gutter, end = gutter, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
            state,
        ) { GalleryTile(pages, it, { onPage(it) }) }
    }
}

@Composable
private fun GalleryTile(pages: GalleryPages, index: Int, onSelect: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // A thumbnail comes in one size only, so nothing has to be measured before it is asked for.
    val request = remember(pages, index) { ImageRequest.Builder(context).data(pages.thumbnail(index)).size(Size.ORIGINAL).build() }
    val painter = rememberAsyncImagePainter(request)
    val state by painter.state.collectAsState()
    val picture = (state as? AsyncImagePainter.State.Success)?.painter
    val shape = picture?.intrinsicSize?.takeIf { it.isSpecified && it.height > 0f }?.let { it.width / it.height } ?: pages.shape(index)
    PageTile(index, shape, onSelect, modifier) {
        if (picture != null) {
            Image(picture, stringResource(MR.strings.tsuzuki_page_n, index + 1), Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
    }
}

/** Tiles that stand in the row until the number of pages is known. */
private const val WaitingTiles = 12
private val RowTile: Dp = 116.dp
