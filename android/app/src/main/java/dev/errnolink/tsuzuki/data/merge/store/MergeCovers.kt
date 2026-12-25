package dev.errnolink.tsuzuki.data.merge.store

import eu.kanade.tachiyomi.data.cache.CoverCache
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The covers the reader chose are files named by title id, so no transaction moves them. The cover of the old
 * merged title goes on its owner, and the owner's own one waits beside it for the way back. Both steps can be
 * repeated after a crash.
 */
internal class MergeCovers(
    private val fileOf: (Long) -> File = { Injekt.get<CoverCache>().getCustomCoverFile(it) },
) {
    fun toOwner(parentId: Long, ownerId: Long) {
        val chosen = fileOf(parentId)
        if (!chosen.exists()) return
        val own = fileOf(ownerId)
        val kept = kept(ownerId)
        // An empty file says that the owner had none.
        if (!kept.exists()) if (own.exists()) copy(own, kept) else kept.createNewFile()
        copy(chosen, own)
        chosen.delete()
    }

    /** Nothing to do when the merged title had no cover of its own: the owner's never changed hands. */
    fun back(parentId: Long, ownerId: Long) {
        val kept = kept(ownerId)
        if (!kept.exists()) return
        val own = fileOf(ownerId)
        val chosen = fileOf(parentId)
        // What the title shows now, also when the reader changed or removed it since.
        if (kept.length() > 0) {
            if (own.exists()) copy(own, chosen) else chosen.delete()
            move(kept, own)
        } else {
            if (own.exists()) move(own, chosen)
            kept.delete()
        }
    }

    private fun kept(ownerId: Long) = fileOf(ownerId).let { File(it.parentFile, it.name + ".unmerged") }

    private fun copy(from: File, to: File) {
        val part = File(to.parentFile, to.name + ".part")
        from.copyTo(part, overwrite = true)
        move(part, to)
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
