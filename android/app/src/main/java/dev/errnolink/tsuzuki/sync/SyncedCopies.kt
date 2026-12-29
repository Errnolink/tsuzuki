package dev.errnolink.tsuzuki.sync

import android.content.Context
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What this phone and the other side agreed on at the last sync, as fingerprints. A copy that is still the agreed one
 * wasn't changed since, whatever the clocks say. Without the file, or when it can't be read, nothing counts as agreed:
 * then both sides may have changed something and no progress is given up.
 */
class SyncedCopies(private val file: File) {

    /** The titles and chapters in the file on WebDAV or Google Drive. */
    class Agreed(private val prints: LongArray = LongArray(0)) {
        operator fun contains(manga: BackupManga) = prints.binarySearch(print(manga)) >= 0
        fun holds(manga: BackupManga, chapter: BackupChapter) = prints.binarySearch(print(manga, chapter)) >= 0
    }

    fun titles() = Agreed(read())

    fun rememberTitles(library: List<BackupManga>) {
        val prints = library.flatMap { manga -> manga.chapters.map { print(manga, it) } + print(manga) }
        write(prints.toLongArray().apply { sort() })
    }

    /** The agreed fingerprint of each tracker link, by [linkKey]. */
    fun links(): Map<Long, Long> = read().toList().chunked(2).filter { it.size == 2 }.associate { (key, print) -> key to print }

    /** [uploaded] went to the other side, which [answered] with the titles it holds otherwise. */
    fun rememberLinks(uploaded: List<BackupManga>, answered: List<BackupManga>, keep: Boolean) {
        val links = if (keep) links().toMutableMap() else mutableMapOf()
        (uploaded + answered).forEach { manga ->
            manga.tracking.forEach { links[linkKey(manga.source, manga.url, it.syncId)] = print(it) }
        }
        write(links.flatMap { (key, print) -> listOf(key, print) }.toLongArray())
    }

    private fun read(): LongArray = try {
        if (!file.exists()) {
            LongArray(0)
        } else {
            DataInputStream(file.inputStream().buffered()).use { input ->
                LongArray(input.readInt()) { input.readLong() }
            }
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "The copies of the last sync can't be read" }
        LongArray(0)
    }

    private fun write(prints: LongArray) {
        val new = File(file.path + ".new")
        try {
            DataOutputStream(new.outputStream().buffered()).use { output ->
                output.writeInt(prints.size)
                prints.forEach(output::writeLong)
            }
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            // The older file stays. What changed since then counts as changed on both sides, which loses nothing.
            logcat(LogPriority.WARN, e) { "The copies of this sync can't be kept" }
            new.delete()
        }
    }

    companion object {
        fun titlesOf(context: Context) = SyncedCopies(File(context.noBackupFilesDir, "synced_titles"))
        fun linksOf(context: Context) = SyncedCopies(File(context.noBackupFilesDir, "synced_links"))

        fun linkKey(source: Long, url: String, tracker: Int) = print("link", source, url, tracker)

        @Suppress("DEPRECATION")
        fun print(link: BackupTracking) = print(
            link.syncId, if (link.mediaIdInt != 0) link.mediaIdInt.toLong() else link.mediaId, link.lastChapterRead,
            link.status, link.score, link.startedReadingDate, link.finishedReadingDate, link.private,
        )

        // A changed link doesn't count up the title's version, so the links are looked at too.
        private fun print(manga: BackupManga) =
            print("title", manga.source, manga.url, manga.version, *manga.tracking.map(::print).sorted().toTypedArray())

        private fun print(manga: BackupManga, chapter: BackupChapter) = print(
            "chapter", manga.source, manga.url, chapter.url, chapter.version, chapter.read, chapter.bookmark, chapter.lastPageRead,
        )

        /** FNV-1a with 64 bits. */
        private fun print(vararg parts: Any): Long {
            var hash = -3750763034362895579L
            parts.forEach { part ->
                part.toString().forEach { hash = (hash xor it.code.toLong()) * 1099511628211L }
                hash = (hash xor 0xFFFFF) * 1099511628211L
            }
            return hash
        }
    }
}
