package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Live scroll position and visible viewport span emitted by [ComposeWebtoonViewer]. */
data class WebtoonProgressState(
    val progress: Float = 0f,
    val viewportFraction: Float = 0.22f,
    val pageIndex: Int = -1,
    val inPageFraction: Float = 0f,
)
