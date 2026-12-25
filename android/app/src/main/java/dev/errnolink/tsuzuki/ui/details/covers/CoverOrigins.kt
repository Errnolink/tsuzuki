package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.toSize

/** The places of the covers on title pages, from where the big cover starts and where it returns to. */
internal object CoverOrigins {
    /** On the screen rather than in a window, since the big cover has a window of its own. */
    private val places = mutableStateMapOf<Long, Rect>()

    /** The title whose cover is out of its place at the moment. */
    var away by mutableStateOf<Long?>(null)

    fun place(mangaId: Long): Rect? = places[mangaId]?.takeIf { it.width > 0f && it.height > 0f }
    fun put(mangaId: Long, place: Rect?) {
        if (place == null) places.remove(mangaId) else places[mangaId] = place
    }
}

/** Marks a title page's cover as the place the big cover comes from. */
internal fun Modifier.coverOrigin(mangaId: Long): Modifier = composed {
    DisposableEffect(mangaId) { onDispose { CoverOrigins.put(mangaId, null) } }
    onGloballyPositioned { at ->
        // The layers above may scale it, so its size on the screen comes from its far corner.
        val start = at.positionOnScreen()
        val size: Size = at.size.toSize()
        CoverOrigins.put(mangaId, Rect(start, size))
    }.graphicsLayer { alpha = if (CoverOrigins.away == mangaId) 0f else 1f }
}
