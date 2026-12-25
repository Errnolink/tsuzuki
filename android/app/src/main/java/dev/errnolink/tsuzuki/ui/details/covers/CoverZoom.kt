package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.LocalCoverShape
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.viewer.ReaderPageImageSource
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover

/** The cover that fills the screen, and how far it has come from its place [from] to there. */
@Stable
internal class CoverZoom(val item: CoverItem, val from: Rect) {
    val part = Animatable(0f)
    var leaves by mutableStateOf(false)
}

/** One cover over the whole screen, to look at closely. A tap brings it back to where it was. */
@Composable
internal fun ZoomedCover(zoom: CoverZoom, manga: Manga, custom: Boolean, room: Rect, label: String, onGone: () -> Unit) {
    val context = LocalContext.current
    val reduced = TsuzukiTheme.motion.reduced
    val ground = TsuzukiTheme.colors.background
    val radius = LocalCoverShape.current.radius
    val item = zoom.item
    val full = remember(zoom) {
        val ratio = zoom.from.width / zoom.from.height
        val width = minOf(room.width, room.height * ratio)
        Rect(room.center.x - width / 2f, room.center.y - width / ratio / 2f, room.center.x + width / 2f, room.center.y + width / ratio / 2f)
    }
    val source = remember(zoom) {
        ReaderPageImageSource(ImageRequest.Builder(context).data(item.picture(manga, custom)).size(Size.ORIGINAL).crossfade(false).build(), context.imageLoader)
    }
    val image = rememberZoomableImageState(rememberZoomableState(ZoomSpec(maxZoomFactor = 4f)))
    LaunchedEffect(zoom.leaves) {
        if (zoom.leaves) image.zoomableState.resetZoom()
        zoom.part.animateTo(if (zoom.leaves) 0f else 1f, KasaneSprings.nav(reduced))
        if (zoom.leaves) onGone()
    }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(ground, alpha = zoom.part.value.coerceIn(0f, 1f)) }) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val part = zoom.part.value.coerceIn(0f, 1f)
                val at = lerp(zoom.from, full, part)
                val scale = at.width / full.width
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = scale
                scaleY = scale
                translationX = at.left - full.left * scale
                translationY = at.top - full.top * scale
                // On its way it has the corners of a cover; there it has the whole screen to move in.
                clip = part < 1f
                shape = Around(full, radius.toPx() * (1f - part) / scale)
            },
        ) {
            if (!image.isImageDisplayed) {
                AsyncImage(if (item.current) manga.asMangaCover() else item.artwork!!.thumbnailUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            ZoomableImage(
                source,
                null,
                Modifier.fillMaxSize().semantics { contentDescription = label },
                state = image,
                contentScale = ContentScale.Fit,
                onClick = { zoom.leaves = true },
            )
        }
    }
}

private class Around(private val rect: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}
