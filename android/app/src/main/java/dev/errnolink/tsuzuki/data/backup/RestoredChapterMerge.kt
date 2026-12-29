package dev.errnolink.tsuzuki.data.backup

import tachiyomi.domain.chapter.model.Chapter

object RestoredChapterMerge {

    fun merge(incoming: Chapter, local: Chapter, isSync: Boolean): Chapter {
        val base = (if (isSync) incoming else incoming.copyFrom(local)).copy(
            id = local.id,
            bookmark = incoming.bookmark || local.bookmark,
            memo = if (incoming.memo.isEmpty()) local.memo else incoming.memo,
            sourceOrder = maxOf(incoming.sourceOrder, local.sourceOrder),
            dateUpload = minOf(incoming.dateUpload, local.dateUpload),
        )
        if (isSync) {
            val localNewer = local.version > incoming.version
            return base.copy(
                // The merge kept the bookmarks of both sides. A newer copy without one had it removed.
                bookmark = when {
                    localNewer -> local.bookmark
                    local.version == incoming.version -> base.bookmark
                    else -> incoming.bookmark
                },
                read = if (localNewer) local.read else incoming.read,
                lastPageRead = if (localNewer) local.lastPageRead else incoming.lastPageRead,
                version = maxOf(incoming.version, local.version),
            )
        }
        return base.copy(
            read = base.read || local.read,
            lastPageRead = maxOf(base.lastPageRead, local.lastPageRead),
            // File restores are local writes. The chapter trigger adds one iff progress changes.
            version = maxOf(local.version, incoming.version),
        )
    }
}
