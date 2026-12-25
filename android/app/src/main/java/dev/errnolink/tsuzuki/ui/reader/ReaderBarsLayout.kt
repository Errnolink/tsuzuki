package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.runtime.Immutable
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState

// SY -->
/** Where the page slider stands. */
enum class NavBarType {
    VerticalRight,
    VerticalLeft,
    Bottom,
}
// SY <--

/**
 * What the reader shows around the page. [readerBarsLayout] is the only place that decides it; the bars ask nothing
 * else about settings or the way the screen is held.
 */
@Immutable
data class ReaderBarsLayout(
    /** The page steps back on it: a line above, one row below. Null for as long as no viewer stands. */
    val stage: ReaderStageState?,
    val slider: NavBarType,
    /** A long strip has its small pages beside a slider at the side. */
    val smallPagesAtSide: Boolean,
) {
    val sliderAtSide: Boolean get() = slider != NavBarType.Bottom
    val sliderOnLeft: Boolean get() = slider == NavBarType.VerticalLeft
}

/** What the reader chose about the slider in the settings. */
@Immutable
data class ReaderSliderChoice(val alwaysBottom: Boolean, val sideInLandscape: Boolean, val leftHanded: Boolean)

/** A slider at the side belongs to pages that follow each other downwards: a long [strip], or pages turned [vertical]ly. */
fun readerBarsLayout(
    stage: ReaderStageState?,
    strip: Boolean,
    vertical: Boolean,
    landscape: Boolean,
    choice: ReaderSliderChoice,
): ReaderBarsLayout {
    val atSide = (strip || vertical) && !choice.alwaysBottom && (!landscape || choice.sideInLandscape)
    val slider = when {
        !atSide -> NavBarType.Bottom
        choice.leftHanded -> NavBarType.VerticalLeft
        else -> NavBarType.VerticalRight
    }
    return ReaderBarsLayout(stage, slider, smallPagesAtSide = strip && atSide)
}
