// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): eu/kanade/tachiyomi/ui/reader/viewer/pager/PagerScrollAnchorResolver.kt
package dev.errnolink.tsuzuki.reader.engine.viewer.pager

import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransition
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import dev.errnolink.tsuzuki.reader.engine.model.isEquivalentTo

/**
 * Pure domain resolver that computes the target scroll index needed to preserve the user's reading
 * position across dynamic list updates (chapter prepends, appends, dual-page shift re-chunking, or
 * transition seam pruning) in paginated viewers.
 */
object PagerScrollAnchorResolver {

    data class AnchorTarget(
        val index: Int,
        val item: ReaderUiItem,
    )

    enum class ChapterBoundary {
        START,
        END,
    }

    /**
     * Resolves the target item index at the specified [boundary] (START or END) for [chapterId],
     * taking the viewer reading direction [isRtl] into account.
     */
    fun resolveChapterBoundaryIndex(
        items: List<ReaderUiItem>,
        chapterId: Long?,
        isRtl: Boolean,
        boundary: ChapterBoundary = ChapterBoundary.START,
    ): Int? {
        if (items.isEmpty() || chapterId == null || chapterId <= 0L) return null
        val isForward = (boundary == ChapterBoundary.START) xor isRtl
        val index =
            if (isForward) {
                items.indexOfFirst { it.chapterId == chapterId }
            } else {
                items.indexOfLast { it.chapterId == chapterId }
            }
        return index.takeIf { it != -1 }
    }

    /**
     * Calculates the new target index when [items] changes, to seamlessly anchor the viewport to
     * the previously read item. Returns null if Compose already maintained the anchor or no
     * re-anchoring is required.
     */
    fun resolveReanchorTarget(
        items: List<ReaderUiItem>,
        lastActiveItem: ReaderUiItem?,
        currentVisibleIndex: Int,
        previousItems: List<ReaderUiItem>? = null,
        isRtl: Boolean = false,
        activeChapterId: Long? = null,
    ): AnchorTarget? {
        if (items.isEmpty()) return null

        val currentItem = items.getOrNull(currentVisibleIndex)
        val activeItem = lastActiveItem ?: previousItems?.getOrNull(currentVisibleIndex)

        // If target item belongs to an obsolete chapter, anchor directly to active chapter start
        if (
            activeChapterId != null &&
                activeItem?.chapterId != null &&
                activeItem.chapterId != activeChapterId
        ) {
            val boundaryIndex =
                resolveChapterBoundaryIndex(
                    items = items,
                    chapterId = activeChapterId,
                    isRtl = isRtl,
                    boundary = ChapterBoundary.START,
                )
            if (boundaryIndex != null && boundaryIndex != currentVisibleIndex) {
                return AnchorTarget(boundaryIndex, items[boundaryIndex])
            }
        }

        val targetItem = activeItem ?: return null
        fun matches(candidate: ReaderUiItem): Boolean {
            if (targetItem !is ReaderUiItem.Page || candidate !is ReaderUiItem.Page) {
                return candidate.isEquivalentTo(targetItem)
            }
            val page = targetItem.page
            if (candidate.extraPage?.isFromSamePage(page) == true) return true
            if (!candidate.page.isFromSamePage(page)) return false
            return candidate.page.firstHalf == null || candidate.page.firstHalf == (page.firstHalf ?: true)
        }
        if (currentItem != null && matches(currentItem)) return null
        val newIndex = items.indexOfFirst(::matches)

        if (newIndex != -1 && newIndex != currentVisibleIndex) {
            return AnchorTarget(newIndex, items[newIndex])
        }

        if (newIndex == -1 && targetItem is ReaderUiItem.Transition) {
            val trans = targetItem.transition
            if (activeChapterId == trans.from.chapter.id) {
                val edge = if (trans is ChapterTransition.Next) ChapterBoundary.END else ChapterBoundary.START
                val index = resolveChapterBoundaryIndex(items, activeChapterId, isRtl, edge)
                if (index != null) return AnchorTarget(index, items[index])
            }
            val toChapter = trans.to
            if (toChapter != null) {
                val toChapterId = toChapter.chapter.id
                val boundary =
                    if (trans is ChapterTransition.Next) {
                        ChapterBoundary.START
                    } else {
                        ChapterBoundary.END
                    }
                val boundaryIndex =
                    resolveChapterBoundaryIndex(
                        items = items,
                        chapterId = toChapterId,
                        isRtl = isRtl,
                        boundary = boundary,
                    )
                if (boundaryIndex != null) {
                    return AnchorTarget(boundaryIndex, items[boundaryIndex])
                }
            }
        }

        // Fallback: If target was obsolete or not found, anchor to the start boundary of the active
        // chapter
        if (newIndex == -1 && activeChapterId != null) {
            val boundaryIndex =
                resolveChapterBoundaryIndex(
                    items = items,
                    chapterId = activeChapterId,
                    isRtl = isRtl,
                    boundary = ChapterBoundary.START,
                )
            if (boundaryIndex != null && boundaryIndex != currentVisibleIndex) {
                return AnchorTarget(boundaryIndex, items[boundaryIndex])
            }
        }

        return null
    }
}
