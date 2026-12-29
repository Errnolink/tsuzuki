package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage

/** How a strip lies on the screen: what its preview has to repeat to be the same picture. */
data class StripLook(val sideShare: Float, val gap: Float, val canvas: Color)

/** The page of one pager slot: the part of it that is drawn, and whether the reader zoomed into it. */
@Stable
class StagePageSlot {
    var drawn: () -> Rect by mutableStateOf({ Rect.Zero })
    var zoomed: () -> Boolean by mutableStateOf({ false })

    /** What the page itself paints around its picture, which can follow the picture's own edge. */
    var ground: Color? by mutableStateOf(null)
}

/**
 * Shared by the viewer, which steps back, and the controls, which stand around and over it. They live in two
 * views, so the state sits between them. Everything that moves is read while drawing only: no page
 * is measured, laid out or decoded again on the way.
 */
@Stable
class ReaderStageState {
    /** 0 while reading, 1 with the page stepped back. A spring may pass 1 for a moment. */
    val progress = Animatable(0f)

    /** Where [progress] is heading. */
    var open by mutableStateOf(false)

    /** A finger drives [progress]; the animation waits for it. */
    var held by mutableStateOf(false)

    /** The lower end of the top line in window pixels, measured by it. Zero until it was drawn once. */
    var topEdge by mutableFloatStateOf(0f)

    // Where the controls stand over the page, in window pixels, written as they are placed. Empty while they are not there.
    var topLineAt = Rect.Zero
    var rowAt = Rect.Zero
    var sliderAt = Rect.Zero
    var noticeAt = Rect.Zero

    /** Whether the controls show more than themselves over the page, such as a card or the small pages. Set by them. */
    var covered: () -> Boolean by mutableStateOf({ false })

    /** How far a card that changes the page reaches up from the bottom, in window pixels. Set by the controls, read while drawing. */
    var cardHeight: () -> Float by mutableStateOf({ 0f })

    /** What such a card takes of the window's right side, in pixels; 0 where it stands below the page. */
    var cardBeside by mutableFloatStateOf(0f)

    /** How far the page is on its way to its place by that card, 0 to 1. Set by the controls, read while drawing. */
    var cardProgress: () -> Float by mutableStateOf({ 0f })

    var viewport by mutableStateOf(Size.Zero)

    /** Margins, gaps and ground of the open strip; set by the viewer's host. */
    var stripLook by mutableStateOf(StripLook(0f, 0f, StageColor))
    var origin by mutableStateOf(Offset.Zero)

    /** The page in the middle; none in a strip. */
    var slot by mutableStateOf<StagePageSlot?>(null)

    /** Where the viewer stands once it stepped back; set by its frame. */
    var pose: () -> StagePose = { StagePose(1f, 0f, 0f) }

    /** The small picture the controls hold of a page. It stands in for the page until that is drawn, so letting go of the slider shows no blank page. */
    var small: (ReaderPage) -> ImageBitmap? by mutableStateOf({ null })

    // Set by the viewer's host.
    var onOpen: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onNeighbour: (Int) -> Unit = {}
    var onJump: (index: Int, inPage: Float) -> Unit = { _, _ -> }

    /** Stepping back once more, by pinch. Set by the controls, which show the whole chapter. */
    var onWholeChapter: () -> Unit = {}
}

val LocalReaderStage = compositionLocalOf<ReaderStageState?> { null }

/** The slot a page reports to while it is a card on the stage. */
val LocalStagePageSlot = compositionLocalOf<StagePageSlot?> { null }

/** Dark in both themes: a page is judged best against the dark, and the controls stay quiet there. */
val StageColor = Color(0xFF0E0F13)

