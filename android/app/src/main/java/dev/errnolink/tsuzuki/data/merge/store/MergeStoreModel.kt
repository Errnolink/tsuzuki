package dev.errnolink.tsuzuki.data.merge.store

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One constant switches the Neko-style merges on. Off: no table of migration 60 is read or written by the app. */
object MergeStoreSwitch {
    const val ENABLED = true
    const val PLAN_VERSION = 1

    /** Stages of the plan's section 4, in order. A stop after any of them leaves the old rows or the new, never both. */
    const val CLAIM = 1
    const val MEMBERSHIP = 2
    const val METADATA = 3
    const val RELEASES = 4
    const val HISTORY = 5
    const val TRACKERS = 6
    const val REFERENCES = 7
    const val RETIRE = 8
}

/** What the runner demands before a title is converted: a recoverable backup made now and verified. */
@kotlinx.serialization.Serializable
data class BackupReceipt(val name: String, val verified: Boolean, val dbGeneration: Long)

sealed class Conversion {
    data class Converted(val ownerId: Long, val releases: Int, val trackers: Int) : Conversion()
    data class Refused(val reason: String) : Conversion()
    class AlreadyDone(val ownerId: Long) : Conversion()
}

/** Thrown when the comparison at the end of a conversion finds a difference. The title keeps its old rows. */
class CheckFailed(message: String) : Exception(message)

/** Thrown by [MergeStore] when a test asks it to stop, as a crash would. The transaction is rolled back. */
internal class StoppedAfterStage(stage: Int) : Exception("stopped after stage $stage")

/** Where the files of a listing are: the source's folder and the listing's folder, as the download provider names them. */
fun interface FolderTokens {
    fun of(source: Long, title: String): Pair<String?, String?>
}

/** A manga row with every column, as the journal keeps it for the way back. */
internal class RawManga(val id: Long, val values: MangaRowValues, val isSyncing: Long) {
    val asJson: JsonObject
        get() = JsonObject(values.asJson + ("_id" to JsonPrimitive(id)))
}

@Suppress("LongParameterList")
internal fun rawManga(
    id: Long,
    source: Long,
    url: String,
    artist: String?,
    author: String?,
    description: String?,
    genre: List<String>?,
    title: String,
    status: Long,
    thumbnailUrl: String?,
    favorite: Boolean,
    lastUpdate: Long?,
    nextUpdate: Long?,
    initialized: Boolean,
    viewer: Long,
    chapterFlags: Long,
    coverLastModified: Long,
    dateAdded: Long,
    filteredScanlators: String?,
    updateStrategy: UpdateStrategy,
    calculateInterval: Long,
    lastModifiedAt: Long,
    favoriteModifiedAt: Long?,
    version: Long,
    isSyncing: Long,
    notes: String,
    memo: JsonObject,
): RawManga = RawManga(
    id,
    MangaRowValues(
        source, url, artist, author, description, genre, title, status, thumbnailUrl, favorite, lastUpdate, nextUpdate,
        initialized, viewer, chapterFlags, coverLastModified, dateAdded, filteredScanlators, updateStrategy,
        calculateInterval, lastModifiedAt, favoriteModifiedAt, version, isSyncing == 1L, notes, memo,
    ),
    isSyncing,
)

internal fun rawManga(json: JsonObject) = RawManga(json.number("_id"), mangaRowValues(json), if (json.flag("isSyncing")) 1L else 0L)

/** A chapter row as far as the conversion moves it: its id never changes. */
internal class RawChapter(val id: Long, val mangaId: Long, val url: String, val isSyncing: Long) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "mangaId" to JsonPrimitive(mangaId),
                "url" to JsonPrimitive(url),
                "isSyncing" to JsonPrimitive(isSyncing),
            ),
        )
}

internal class LegacyTrack(val mangaId: Long, val columns: TrackColumns) {
    val asJson: JsonObject get() = JsonObject(columns.asJson + ("mangaId" to JsonPrimitive(mangaId)))
}

internal class LegacyLink(val mangaId: Long, val categoryId: Long) {
    val asJson: JsonObject
        get() = JsonObject(mapOf("mangaId" to JsonPrimitive(mangaId), "categoryId" to JsonPrimitive(categoryId)))
}

internal class LegacyScanlator(val mangaId: Long, val scanlator: String) {
    val asJson: JsonObject
        get() = JsonObject(mapOf("mangaId" to JsonPrimitive(mangaId), "scanlator" to JsonPrimitive(scanlator)))
}

internal class LegacyRef(
    val infoManga: Boolean,
    val getChapterUpdates: Boolean,
    val chapterSortMode: Long,
    val chapterPriority: Long,
    val downloadChapters: Boolean,
    val mergeId: Long,
    val mergeUrl: String,
    val mangaId: Long?,
    val mangaUrl: String,
    val mangaSource: Long,
) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "infoManga" to JsonPrimitive(infoManga),
                "getChapterUpdates" to JsonPrimitive(getChapterUpdates),
                "chapterSortMode" to JsonPrimitive(chapterSortMode),
                "chapterPriority" to JsonPrimitive(chapterPriority),
                "downloadChapters" to JsonPrimitive(downloadChapters),
                "mergeId" to JsonPrimitive(mergeId),
                "mergeUrl" to JsonPrimitive(mergeUrl),
                "mangaId" to jsonLong(mangaId),
                "mangaUrl" to JsonPrimitive(mangaUrl),
                "mangaSource" to JsonPrimitive(mangaSource),
            ),
        )

    companion object {
        fun fromJson(json: JsonObject) = LegacyRef(
            json.flag("infoManga"), json.flag("getChapterUpdates"), json.number("chapterSortMode"),
            json.number("chapterPriority"), json.flag("downloadChapters"), json.number("mergeId"),
            json.text("mergeUrl").orEmpty(), json.nullableLong("mangaId"), json.text("mangaUrl").orEmpty(),
            json.number("mangaSource"),
        )
    }
}

internal class LegacyMetadata(
    val mangaId: Long,
    val uploader: String?,
    val extra: String,
    val indexedExtra: String?,
    val extraVersion: Long,
    val tags: List<LegacyTag>,
    val titles: List<LegacyTitle>,
) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "mangaId" to JsonPrimitive(mangaId),
                "uploader" to jsonText(uploader),
                "extra" to JsonPrimitive(extra),
                "indexedExtra" to jsonText(indexedExtra),
                "extraVersion" to JsonPrimitive(extraVersion),
                "tags" to JsonArray(tags.map { it.asJson }),
                "titles" to JsonArray(titles.map { it.asJson }),
            ),
        )

    companion object {
        fun fromJson(json: JsonObject) = LegacyMetadata(
            json.number("mangaId"), json.text("uploader"), json.text("extra").orEmpty(), json.text("indexedExtra"),
            json.number("extraVersion"),
            json.items("tags").map { LegacyTag(it.text("namespace"), it.text("name").orEmpty(), it.number("type")) },
            json.items("titles").map { LegacyTitle(it.text("title").orEmpty(), it.number("type")) },
        )
    }
}

internal class LegacyTag(val namespace: String?, val name: String, val type: Long) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf("namespace" to jsonText(namespace), "name" to JsonPrimitive(name), "type" to JsonPrimitive(type)),
        )
}

internal class LegacyTitle(val title: String, val type: Long) {
    val asJson: JsonObject get() = JsonObject(mapOf("title" to JsonPrimitive(title), "type" to JsonPrimitive(type)))
}

/** The old shape of one group: every row the conversion removes or changes, and the records as the app backs them up. */
internal class LegacyState(
    val mangas: List<RawManga>,
    val chapters: List<RawChapter>,
    val tracks: List<LegacyTrack>,
    val links: List<LegacyLink>,
    val scanlators: List<LegacyScanlator>,
    val refs: List<LegacyRef>,
    val metadata: List<LegacyMetadata>,
    val records: JsonArray,
) {
    /** True when the rows are there. A title restored from a file has its old shape only on paper. */
    val hasRows: Boolean get() = mangas.isNotEmpty()

    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "mangas" to JsonArray(mangas.map { it.asJson }),
                "chapters" to JsonArray(chapters.map { it.asJson }),
                "tracks" to JsonArray(tracks.map { it.asJson }),
                "links" to JsonArray(links.map { it.asJson }),
                "scanlators" to JsonArray(scanlators.map { it.asJson }),
                "refs" to JsonArray(refs.map { it.asJson }),
                "metadata" to JsonArray(metadata.map { it.asJson }),
                "records" to records,
            ),
        )

    companion object {
        fun fromJson(json: JsonObject) = LegacyState(
            mangas = json.items("mangas").map(::rawManga),
            chapters = json.items("chapters").map {
                RawChapter(it.number("id"), it.number("mangaId"), it.text("url").orEmpty(), it.number("isSyncing"))
            },
            tracks = json.items("tracks").map {
                LegacyTrack(it.number("mangaId"), trackColumns(it, fromColumns = true))
            },
            links = json.items("links").map { LegacyLink(it.number("mangaId"), it.number("categoryId")) },
            scanlators = json.items("scanlators").map { LegacyScanlator(it.number("mangaId"), it.text("scanlator").orEmpty()) },
            refs = json.items("refs").map(LegacyRef::fromJson),
            metadata = json.items("metadata").map(LegacyMetadata::fromJson),
            records = json["records"] as? JsonArray ?: JsonArray(emptyList()),
        )
    }
}

/** A tracker record's columns as a row of `manga_sync` names them. */
internal fun TrackColumns.insert(db: tachiyomi.data.Database, mangaId: Long) {
    db.merge_storeQueries.insertTrackRow(
        mangaId, syncId, remoteId, libraryId, title, lastChapterRead, totalChapters, status, score, remoteUrl, startDate,
        finishDate, private,
    )
}
