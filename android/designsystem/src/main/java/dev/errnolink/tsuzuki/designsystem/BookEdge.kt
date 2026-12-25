package dev.errnolink.tsuzuki.designsystem

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Whether covers show the fold beside a book's spine. */
val LocalBookEdge = staticCompositionLocalOf { false }

/** Never more of a cover than this, so a small one in a list keeps its picture. */
private const val EdgeShare = 0.11f
private val EdgeWidth = 16.dp

/** The fold beside the spine: a dark line and the light it catches, drawn over the picture. */
fun Modifier.bookEdge(): Modifier = drawWithCache {
    val width = minOf(EdgeWidth.toPx(), size.width * EdgeShare)
    val fold = Brush.horizontalGradient(
        0f to Color.White.copy(alpha = 0.16f),
        0.25f to Color.Black.copy(alpha = 0.22f),
        0.45f to Color.White.copy(alpha = 0.12f),
        1f to Color.Transparent,
        endX = width,
    )
    onDrawWithContent {
        drawContent()
        drawRect(fold, size = size.copy(width = width))
    }
}
