package dev.errnolink.tsuzuki.ui.feed

internal enum class FeedHostTab {
    FEED,
    HISTORY,
}

internal fun canMarkLibraryItems(chip: FeedChip, loggedIn: Boolean, hideInLibrary: Boolean): Boolean = when (chip) {
    FeedChip.MANGADEX -> !loggedIn && !hideInLibrary // Signed out, this chip falls back to All.
    FeedChip.ALL -> !hideInLibrary
    FeedChip.LIBRARY, FeedChip.UNREAD -> true
}

/** The unread library chapters "Mark all read" may mark for this Feed selection; none when the chip hides library items. */
internal fun feedMarkAllIds(chip: FeedChip, loggedIn: Boolean, hideInLibrary: Boolean, libraryUnreadIds: List<Long>): List<Long> =
    if (canMarkLibraryItems(chip, loggedIn, hideInLibrary)) libraryUnreadIds else emptyList()

internal fun canMarkChapterRead(chapter: FeedChapterItem): Boolean =
    chapter.chapterId != null && !chapter.isRead

internal fun canMarkGroupRead(group: FeedTitleGroup): Boolean =
    group.chapters.any(::canMarkChapterRead)

internal fun markableUnreadCount(groups: Collection<FeedTitleGroup>): Int =
    groups.sumOf { group -> group.chapters.count(::canMarkChapterRead) }

internal fun markableChapterIds(groups: Collection<FeedTitleGroup>): List<Long> =
    groups
        .asSequence()
        .flatMap { it.chapters.asSequence() }
        .filter(::canMarkChapterRead)
        .mapNotNull(FeedChapterItem::chapterId)
        .distinct()
        .toList()
