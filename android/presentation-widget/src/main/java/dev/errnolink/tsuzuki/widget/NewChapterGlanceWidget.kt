package dev.errnolink.tsuzuki.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.collectAsState
import androidx.core.graphics.drawable.toBitmap
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import eu.kanade.tachiyomi.util.system.dpToPx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.presentation.widget.R

/** Shows the pinned titles that have a new chapter, and nothing at all while none has. */
class NewChapterGlanceWidget : GlanceAppWidget(errorUiLayout = R.layout.new_chapter_widget_empty) {

    override val sizeMode = SizeMode.Exact

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId): Unit = coroutineScope {
        // This waits for the first answer, so there is no loading picture to flash on the home screen. Glance keeps the
        // content alive for a while after an update; later changes in that time arrive through the same flow.
        val pictures = NewChapters().subscribe(GlanceAppWidgetManager(context).getAppWidgetId(id))
            .mapLatest { state -> state to state.covers(context) }
            .combine(wallpaperIsLight(context), ::Pair)
            // Glance runs on the main thread.
            .flowOn(Dispatchers.Default)
            .stateIn(this)
        provideContent {
            val (picture, lightWallpaper) = pictures.collectAsState().value
            NewChapterWidgetContent(picture.first, picture.second, lightWallpaper)
        }
    }

    private suspend fun NewChapterWidgetState.covers(context: Context): Map<Long, Bitmap> {
        if (locked) return emptyMap()
        return coroutineScope {
            titles.take(CoversMax).map { async { it.mangaId to loadCover(context, it.cover) } }.awaitAll()
        }.mapNotNull { (id, cover) -> cover?.let { id to it } }.toMap()
    }

    private suspend fun loadCover(context: Context, cover: MangaCover): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(cover)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .precision(Precision.EXACT)
            // Covers are never cropped.
            .scale(Scale.FIT)
            .size(CoverMaxWidth.toInt().dpToPx, CoverMaxHeight.toInt().dpToPx)
            .build()
        return withTimeoutOrNull(CoverTimeoutMillis) {
            context.imageLoader.execute(request).image?.asDrawable(context.resources)?.toBitmap()
        }
    }

    private companion object {
        const val CoverTimeoutMillis = 5_000L
    }
}
