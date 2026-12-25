package dev.errnolink.tsuzuki.work

import com.hippo.unifile.UniFile
import java.io.IOException

/** An automatic backup on its way into [dir]: it gets its name, and the oldest ones go, only when it is complete. */
internal class AutoBackupFile(private val dir: UniFile) {

    fun create(): UniFile? {
        // What a killed run left behind. Only one automatic backup runs at a time.
        dir.findFile(PART_NAME)?.delete()
        return dir.createFile(PART_NAME)
    }

    fun finish(part: UniFile, name: String, names: Regex, keep: Int): UniFile {
        val done = if (dir.findFile(name) == null && runCatching { part.renameTo(name) }.getOrDefault(false)) {
            part
        } else {
            copy(part, name)
        }
        dir.listFiles { _, filename -> names.matches(filename) }
            .orEmpty()
            .sortedByDescending { it.name }
            .drop(keep)
            .forEach { it.delete() }
        return done
    }

    /** For a folder that cannot rename, and for a second backup within a minute. */
    private fun copy(part: UniFile, name: String): UniFile {
        val existed = dir.findFile(name) != null
        val target = dir.createFile(name) ?: throw IOException("Could not create the backup file")
        try {
            part.openInputStream().use { from -> target.openOutputStream().use { from.copyTo(it) } }
        } catch (e: Exception) {
            if (!existed) target.delete()
            throw e
        }
        part.delete()
        return target
    }

    companion object {
        const val PART_NAME = "tsuzuki_backup.part"
    }
}
