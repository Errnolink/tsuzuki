// Kotatsu backup -> the app's own Backup model, so the normal restore pipeline
// (categories, chapter read state, history, stub sources) does the work.
// Format: docs/kotatsu-backup.md. Approach follows galpt/mk-bkconv (MIT).
package dev.errnolink.tsuzuki.backup.kotatsu

import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper.SourceIdentity
import dev.errnolink.tsuzuki.backup.kotatsu.KotatsuSourceResolver.MANGADEX_PARSER
import exh.md.utils.MdUtil
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import mihon.core.common.extensions.JsonObjectEmptyBytes
import tachiyomi.domain.source.model.StubSource
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import java.net.URI

/** A chapter of a title, in the app's own url form (`/chapter/<id>` for MangaDex). */
data class KotatsuChapter(
    val url: String,
    val name: String,
    val chapterNumber: Double,
    val scanlator: String? = null,
    val dateUpload: Long = 0,
)

data class KotatsuConversion(
    val backup: Backup,
    /** Kotatsu parser name -> titles whose source has no installed match. */
    val unmatchedSources: Map<String, Int>,
    val warnings: List<String>,
    val missingSources: List<StubSource>,
    /** Titles whose progress needs a chapter list from an installed source after the offline restore. */
    val awaitingChapters: List<BackupManga>,
) {
    val unmatchedTitles: Int get() = unmatchedSources.values.sum()
}

/**
 * Converts a parsed Kotatsu backup into a [Backup]. Pure: source identities and
 * chapter lists are supplied by the caller (see [KotatsuRestoreSupport] for the
 * on-device wiring), which keeps the mapping testable.
 */
class KotatsuBackupConverter(
    private val sources: List<SourceIdentity>,
    private val mangaDex: SourceIdentity?,
    // A null answer defers the lookup until the titles and progress have been saved.
    private val resolveChapters: suspend (KotatsuManga, Long, String) -> List<KotatsuChapter>? = { _, _, _ -> emptyList() },
) {

    suspend fun convert(backup: KotatsuBackup): KotatsuConversion {
        val warnings = mutableListOf<String>()

        val categories = categoryOrders(backup)
        val backupCategories = categories.map { (category, order) ->
            BackupCategory(name = category.title, order = order, id = category.categoryId)
        }

        val entries = collectManga(backup)

        val unmatched = mutableMapOf<String, Int>()
        val usedSources = LinkedHashMap<Long, BackupSource>()
        val missingSources = linkedMapOf<Long, StubSource>()
        val awaitingChapters = mutableListOf<BackupManga>()
        val backupManga = entries.map { entry ->
            val manga = entry.manga
            val match = entry.match
            usedSources.getOrPut(match.id) { BackupSource(name = match.name, sourceId = match.id) }
            if (match.unmatched) {
                unmatched[match.name] = (unmatched[match.name] ?: 0) + 1
                missingSources.getOrPut(match.id) { StubSource(match.id, match.language, match.name) }
            }
            val positions = entry.history.map {
                KotatsuPosition(
                    it.chapterId, it.page, it.updatedAt.takeIf { time -> time > 0 } ?: it.createdAt,
                    it.percent.takeIf { value -> value in 0f..1f }, it.chapters,
                )
            }
            val chapters = if (match.unmatched || positions.isEmpty() && entry.bookmarks.isEmpty()) {
                emptyList()
            } else {
                resolveChapters(manga, match.id, entry.url)
            }
            val progress = KotatsuProgress(manga.source, positions, entry.bookmarks)
            val resolved = progress.resolve(chapters.orEmpty())
            val remaining = resolved.remaining?.takeIf { it.positions.isNotEmpty() || it.bookmarks.isNotEmpty() }
            if (remaining != null && chapters != null && chapters.isEmpty() && !match.unmatched) {
                warnings += "${manga.title}: chapter list unavailable. Refresh the title to recover its history."
            }
            BackupManga(
                source = match.id,
                url = entry.url,
                title = manga.title,
                artist = manga.author,
                author = manga.author,
                status = statusOf(manga.state),
                thumbnailUrl = manga.coverUrl ?: manga.largeCoverUrl,
                favorite = entry.favorite,
                dateAdded = entry.createdAt,
                categories = entry.categories.mapNotNull { orderOf(categories, it) },
                chapters = resolved.chapters,
                history = resolved.history,
                memo = remaining?.asMemo() ?: JsonObjectEmptyBytes,
                initialized = !chapters.isNullOrEmpty(),
            ).also { if (chapters == null) awaitingChapters += it }
        }

        unmatched.forEach { (name, count) ->
            warnings.add(
                "Kotatsu source $name: $count title(s) restored without their extension. Install the extension and restore again to read them.",
            )
        }
        return KotatsuConversion(
            backup = Backup(
                backupManga = backupManga,
                backupCategories = backupCategories,
                backupSources = usedSources.values.toList(),
            ),
            unmatchedSources = unmatched,
            warnings = warnings,
            missingSources = missingSources.values.toList(),
            awaitingChapters = awaitingChapters,
        )
    }

    /** Categories in Kotatsu's sort order; the list position is the backup order. */
    private fun categoryOrders(backup: KotatsuBackup): List<Pair<KotatsuCategory, Long>> {
        val seen = HashSet<String>()
        return backup.categories
            .sortedBy { it.sortKey }
            .filter { it.title.isNotBlank() && seen.add(it.title.lowercase()) }
            .mapIndexed { index, category -> category to index.toLong() }
    }

    private fun orderOf(categories: List<Pair<KotatsuCategory, Long>>, categoryId: Long): Long? =
        categories.firstOrNull { it.first.categoryId == categoryId }?.second

    private class Entry(
        val manga: KotatsuManga,
        val match: KotatsuSourceMatch,
        val url: String,
        val history: MutableList<KotatsuHistoryEntry> = mutableListOf(),
        val bookmarks: MutableSet<Long> = mutableSetOf(),
        var favorite: Boolean = false,
        var createdAt: Long = 0,
        val categories: MutableSet<Long> = mutableSetOf(),
    )

    private fun collectManga(backup: KotatsuBackup): List<Entry> {
        val byAddress = LinkedHashMap<Pair<Long, String>, Entry>()
        val matches = mutableMapOf<Pair<String, String?>, KotatsuSourceMatch>()
        fun entry(manga: KotatsuManga): Entry {
            val host = runCatching { URI(manga.publicUrl).host }.getOrNull()
            val match = matches.getOrPut(manga.source to host) {
                KotatsuSourceResolver.resolve(manga.source, manga.publicUrl, sources, mangaDex)
            }
            val url = mangaUrl(manga, match)
            return byAddress.getOrPut(match.id to url) { Entry(manga, match, url) }
        }

        for (favourite in backup.favourites) {
            val e = entry(favourite.manga)
            e.favorite = true
            e.categories += favourite.categoryId
            if (favourite.createdAt > e.createdAt) e.createdAt = favourite.createdAt
        }
        for (row in backup.history) {
            val e = entry(row.manga)
            e.history += row
            if (!e.favorite && row.createdAt > 0 && (e.createdAt == 0L || row.createdAt < e.createdAt)) {
                e.createdAt = row.createdAt
            }
        }
        for (group in backup.bookmarks) {
            val e = entry(group.manga)
            group.bookmarks.forEach { e.bookmarks += it.chapterId }
        }
        return byAddress.values.filter { it.url.isNotBlank() }
    }

    /** Kotatsu state string -> Mihon [SManga] status. */
    private fun statusOf(state: String?): Int = when (state?.uppercase()) {
        "ONGOING", "UPCOMING" -> 1
        "FINISHED" -> 2
        "ABANDONED" -> 5
        "PAUSED" -> 6
        else -> 0
    }

    /**
     * MangaDex titles keep the app's own url form (`/manga/<uuid>`); other
     * sources keep Kotatsu's site-relative url, stripped of the source's host
     * when it carries one (the Neko mapper's rule).
     */
    private fun mangaUrl(manga: KotatsuManga, match: KotatsuSourceMatch): String {
        if (manga.source.equals(MANGADEX_PARSER, ignoreCase = true)) {
            val uuid = MdUtil.getMangaId(manga.url.ifBlank { manga.publicUrl })
            if (uuid.isNotBlank()) return MdUtil.buildMangaUrl(uuid)
        }
        val baseUrl = sources.firstOrNull { it.id == match.id }?.baseUrl
        return relativeUrl(manga.url.ifBlank { manga.publicUrl }, baseUrl)
    }

    private fun relativeUrl(url: String, baseUrl: String?): String {
        if (baseUrl == null) return url
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return url
        val base = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return url
        if (host != base) return url
        return URI(url).let { it.rawPath + (it.rawQuery?.let { q -> "?$q" } ?: "") }
    }
}
