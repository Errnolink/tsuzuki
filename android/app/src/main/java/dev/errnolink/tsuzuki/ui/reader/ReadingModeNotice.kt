package dev.errnolink.tsuzuki.ui.reader

internal enum class ReadingModeNotice { None, Mode, AutoWebtoon }

internal fun resolveReadingModeNotice(
    modeChanged: Boolean,
    autoWebtoon: Boolean,
    showMode: Boolean,
): ReadingModeNotice = when {
    !modeChanged || !showMode -> ReadingModeNotice.None
    autoWebtoon -> ReadingModeNotice.AutoWebtoon
    else -> ReadingModeNotice.Mode
}
