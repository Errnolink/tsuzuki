package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.runtime.Immutable
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import eu.kanade.tachiyomi.data.database.models.isRecognizedNumber
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter

fun formatChapterShortName(readerChapter: ReaderChapter?, chapterShortPattern: String): String? {
    val chapter = readerChapter?.chapter ?: return null
    return formatChapterShortName(
        chapterNumber = chapter.chapter_number.toDouble(),
        isRecognized = chapter.isRecognizedNumber,
        name = chapter.name,
        chapterShortPattern = chapterShortPattern,
    )
}


@Immutable
data class ChapterLabels(val previous: String?, val current: String, val next: String?)

fun formatChapterShortName(
    chapterNumber: Double,
    isRecognized: Boolean,
    name: String?,
    chapterShortPattern: String,
): String? = ChapterLabel.formatShortName(
    chapterNumber = chapterNumber,
    isRecognized = isRecognized,
    name = name,
    chapterShortPattern = chapterShortPattern,
)

@Immutable
data class CarouselSide(
    val label: String?,
    val isNext: Boolean,
)

@Immutable
data class CarouselNeighbours(
    val left: CarouselSide,
    val right: CarouselSide,
)

fun resolveCarouselNeighbours(labels: ChapterLabels, isRtl: Boolean): CarouselNeighbours {
    return if (isRtl) {
        CarouselNeighbours(
            left = CarouselSide(labels.next, isNext = true),
            right = CarouselSide(labels.previous, isNext = false),
        )
    } else {
        CarouselNeighbours(
            left = CarouselSide(labels.previous, isNext = false),
            right = CarouselSide(labels.next, isNext = true),
        )
    }
}

@Immutable
data class ReaderArrowConfig(
    val contentDescription: String,
    val enabled: Boolean,
    val isNext: Boolean,
)

fun resolveLeftArrow(isRtl: Boolean, enabledPrevious: Boolean, enabledNext: Boolean, previousLabel: String, nextLabel: String): ReaderArrowConfig {
    return if (isRtl) {
        ReaderArrowConfig(
            contentDescription = nextLabel,
            enabled = enabledNext,
            isNext = true,
        )
    } else {
        ReaderArrowConfig(
            contentDescription = previousLabel,
            enabled = enabledPrevious,
            isNext = false,
        )
    }
}

fun resolveRightArrow(isRtl: Boolean, enabledPrevious: Boolean, enabledNext: Boolean, previousLabel: String, nextLabel: String): ReaderArrowConfig {
    return if (isRtl) {
        ReaderArrowConfig(
            contentDescription = previousLabel,
            enabled = enabledPrevious,
            isNext = false,
        )
    } else {
        ReaderArrowConfig(
            contentDescription = nextLabel,
            enabled = enabledNext,
            isNext = true,
        )
    }
}

/** The page count the chrome shows: "9 / 30", or nothing before the chapter has pages. */
fun readerPageCount(currentPage: Int, totalPages: Int): String? {
    if (totalPages <= 0 || currentPage < 1 || currentPage > totalPages) return null
    return "$currentPage / $totalPages"
}

/** Whether the viewer's report confirms a jump to [landing]; a double-page spread reports both of its pages. */
fun reportsLanding(page: Int, pageText: String, landing: Int): Boolean =
    page == landing || pageText.split('-').any { it.toIntOrNull() == landing }
