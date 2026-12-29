package dev.errnolink.tsuzuki.backup.kotatsu

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import exh.md.utils.MdUtil
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import tachiyomi.data.Database
import tachiyomi.data.MemoColumnAdapter
import java.util.Date
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.ulp

@Serializable
internal data class KotatsuPosition(
    val chapterId: Long,
    val page: Int,
    val at: Long,
    val percent: Float?,
    val chapters: Int,
) {
    private val progress: Float?
        get() {
            val fraction = percent?.takeIf { it in 0f..1f && chapters > 0 } ?: return null
            val value = fraction * chapters
            val nearest = round(value)
            return if (abs(value - nearest) <= value.ulp * 2) nearest else value
        }

    val estimatedChapter: Int? get() = progress?.let { ceil(it).toInt().coerceIn(1, chapters) }

    fun finished(ordinal: Int): Boolean = percent == 1f || ordinal > 0 && progress == ordinal.toFloat()
}

@Serializable
internal data class KotatsuProgress(
    val parser: String,
    val positions: List<KotatsuPosition>,
    val bookmarks: Set<Long>,
    val pending: Boolean = true,
) {
    data class Resolved(val chapters: List<BackupChapter>, val history: List<BackupHistory>, val remaining: KotatsuProgress?)

    fun asMemo() = MemoColumnAdapter.encode(JsonObject(mapOf(KEY to Json.encodeToJsonElement(this))))

    fun resolve(chapters: List<KotatsuChapter>): Resolved {
        if (chapters.isEmpty()) return Resolved(emptyList(), emptyList(), this)
        val dex = parser.equals(KotatsuSourceResolver.MANGADEX_PARSER, ignoreCase = true)
        val byId = HashMap<Long, Int>(chapters.size)
        val restored = chapters.mapIndexed { index, chapter ->
            val id = if (dex) KotatsuIds.mangaId(KotatsuSourceResolver.MANGADEX_PARSER, MdUtil.getChapterId(chapter.url))
            else KotatsuIds.mangaId(parser, chapter.url)
            byId[id] = index
            BackupChapter(
                url = chapter.url, name = chapter.name, scanlator = chapter.scanlator,
                chapterNumber = chapter.chapterNumber.toFloat(), dateUpload = chapter.dateUpload,
                sourceOrder = index.toLong(), version = 1, bookmark = id in bookmarks,
            )
        }
        val history = mutableListOf<BackupHistory>()
        val uncertain = mutableListOf<KotatsuPosition>()
        var waiting = false
        val latest = positions.maxByOrNull { it.at }
        for (position in positions) {
            val exact = byId[position.chapterId]
            val index = exact ?: run {
                uncertain += position
                val ordinal = position.estimatedChapter
                if (ordinal == null) null else chapters.indices.singleOrNull { chapters[it].chapterNumber == ordinal.toDouble() }
                    ?: (chapters.size - ordinal).takeIf { chapters.size == position.chapters }
            }
            if (index == null) {
                waiting = true
                continue
            }
            val target = restored[index]
            history += BackupHistory(target.url, position.at)
            if (exact == null) continue
            target.lastPageRead = maxOf(target.lastPageRead, position.page.toLong())
            if (position !== latest) continue
            val number = chapters[index].chapterNumber
            val ordinal = if (position.chapters == chapters.size) chapters.size - index else 0
            target.read = position.finished(ordinal)
            chapters.forEachIndexed { i, chapter ->
                if (if (number > 0) chapter.chapterNumber >= 0 && chapter.chapterNumber < number else i > index) {
                    restored[i].read = true
                }
            }
        }
        val missingBookmarks = bookmarks - byId.keys
        val remaining = if (uncertain.isEmpty() && missingBookmarks.isEmpty()) null else {
            copy(positions = uncertain, bookmarks = missingBookmarks, pending = waiting || missingBookmarks.isNotEmpty())
        }
        return Resolved(restored, history, remaining)
    }

    companion object {
        const val KEY = "kotatsuProgress"

        fun read(element: JsonElement?): KotatsuProgress? {
            if (element == null) return null
            return try {
                Json.decodeFromJsonElement(serializer(), element)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        fun applyPending(db: Database, mangaId: Long) = with(db) {
            val manga = mangasQueries.getMangaById(mangaId).executeAsOneOrNull() ?: return@with
            val progress = read(manga.memo[KEY])?.takeIf { it.pending } ?: return@with
            val rows = merge_storeQueries.chapterRows(mangaId).executeAsList().sortedBy { it.source_order }
            if (rows.isEmpty()) return@with
            val result = progress.resolve(rows.map { KotatsuChapter(it.url, it.name, it.chapter_number, it.scanlator, it.date_upload) })
            val ids = rows.associate { it.url to it._id }
            result.history.forEach { merge_storeQueries.upsertHistoryMax(ids.getValue(it.url), Date(it.lastRead), 0) }
            rows.forEachIndexed { i, row ->
                val incoming = result.chapters[i]
                val read = incoming.read && !row.read && row.last_page_read == 0L && row.version <= 1L
                val bookmark = incoming.bookmark && !row.bookmark
                val page = incoming.lastPageRead.takeIf { it > 0 && row.last_page_read == 0L && !row.read && row.version <= 1L }
                if (read || bookmark || page != null) {
                    chaptersQueries.update(
                        null, null, null, null, true.takeIf { read }, true.takeIf { bookmark }, page,
                        null, null, null, null, null, 0, null, row._id,
                    )
                }
            }
            if (result.remaining != progress) {
                val memo = manga.memo.toMutableMap()
                if (result.remaining == null) memo.remove(KEY) else memo[KEY] = Json.encodeToJsonElement(result.remaining)
                mangasQueries.setSyncing(mangaId)
                mangasQueries.updateMemoById(JsonObject(memo), mangaId)
                merge_storeQueries.setMangaSyncing(manga.is_syncing, mangaId)
            }
        }
    }
}
