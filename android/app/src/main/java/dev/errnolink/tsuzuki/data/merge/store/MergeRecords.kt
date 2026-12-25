package dev.errnolink.tsuzuki.data.merge.store

import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.domain.manga.model.Manga

/** What one library entry shows (contract F1 to F6): the fields the title's state holds. */
internal val STATE_FIELDS = listOf(
    "favorite", "dateAdded", "categories",
    "title", "artist", "author", "description", "genre", "status", "thumbnailUrl",
    "customTitle", "customArtist", "customAuthor", "customDescription", "customGenre", "customThumbnailUrl", "customStatus",
    "notes",
    "viewer", "viewer_flags", "chapterFlags", "excludedScanlators",
)
internal val CUSTOM_FIELDS = listOf(
    "customTitle", "customArtist", "customAuthor", "customDescription", "customGenre", "customThumbnailUrl", "customStatus",
)

internal fun JsonObject.field(name: String): JsonElement? = this[name]?.takeUnless { it is JsonNull }
internal fun JsonObject.items(name: String): List<JsonObject> = this[name]?.jsonArray?.map { it.jsonObject }.orEmpty()
internal fun JsonObject.texts(name: String): List<String> = this[name]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
internal fun JsonObject.number(name: String): Long = (field(name) as? JsonPrimitive)?.longOrNull ?: 0L
internal fun JsonObject.nullableLong(name: String): Long? = (field(name) as? JsonPrimitive)?.longOrNull
internal fun JsonObject.text(name: String): String? = (field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.real(name: String): Double = (field(name) as? JsonPrimitive)?.doubleOrNull ?: 0.0
internal fun JsonObject.flag(name: String): Boolean = (field(name) as? JsonPrimitive)?.booleanOrNull ?: false
internal fun JsonObject.isFavorite() = (field("favorite") as? JsonPrimitive)?.booleanOrNull ?: true
internal fun JsonObject.key() = OriginKey(number("source"), text("url").orEmpty())
internal fun JsonObject.only(names: Collection<String>) = JsonObject(filterKeys { it in names })
internal fun JsonObject.without(names: Collection<String>) = JsonObject(filterKeys { it !in names })
internal fun List<JsonObject>.array() = JsonArray(this)

internal fun jsonLong(value: Long?) = value?.let(::JsonPrimitive) ?: JsonNull
internal fun jsonText(value: String?) = value?.let(::JsonPrimitive) ?: JsonNull

/** Replaces a non-JSON-object `memo` with `{}` before decoding into SQLite's `JsonObject` column; the raw value stays in the journal. */
internal fun JsonObject.withObjectMemo(): JsonObject {
    val raw = text("memo") ?: return this
    val valid = runCatching { Json.parseToJsonElement(raw) is JsonObject }.getOrDefault(false)
    return if (valid) this else JsonObject(this + ("memo" to JsonPrimitive("{}")))
}

/** An old-shape record (contract section 11) and the app's own backup model of it, both ways. */
@OptIn(ExperimentalSerializationApi::class)
internal fun recordOf(record: JsonObject): BackupManga =
    ProtoBuf.decodeFromByteArray(BackupManga.serializer(), ProtoMessage.MANGA.encode(ProtoMessage.MANGA.canonical(record)))

@OptIn(ExperimentalSerializationApi::class)
internal fun recordJson(record: BackupManga): JsonObject =
    ProtoMessage.MANGA.decode(ProtoBuf.encodeToByteArray(BackupManga.serializer(), record))

/** A chapter row as the app's own backup writes it, so that a reader's view can be compared row by row. */
@OptIn(ExperimentalSerializationApi::class)
internal fun chapterJson(url: String, name: String, scanlator: String?, read: Boolean, bookmark: Boolean, lastPageRead: Long,
    chapterNumber: Double, sourceOrder: Long, dateFetch: Long, dateUpload: Long, lastModifiedAt: Long, version: Long,
    memo: JsonObject): JsonObject =
    ProtoMessage.CHAPTER.decode(
        ProtoBuf.encodeToByteArray(
            BackupChapter.serializer(),
            BackupChapter(
                url = url, name = name, scanlator = scanlator, read = read, bookmark = bookmark, lastPageRead = lastPageRead,
                chapterNumber = chapterNumber.toFloat(), sourceOrder = sourceOrder, dateFetch = dateFetch,
                dateUpload = dateUpload, lastModifiedAt = lastModifiedAt, version = version,
                memo = MemoColumnAdapter.encode(memo),
            ),
        ),
    )

@OptIn(ExperimentalSerializationApi::class)
internal fun historyJson(url: String, lastRead: Long, readDuration: Long): JsonObject =
    ProtoMessage.HISTORY.decode(
        ProtoBuf.encodeToByteArray(
            eu.kanade.tachiyomi.data.backup.models.BackupHistory.serializer(),
            eu.kanade.tachiyomi.data.backup.models.BackupHistory(url = url, lastRead = lastRead, readDuration = readDuration),
        ),
    )

/** The columns of a tracker record, as the app's own `getTrackImpl` fills them: the legacy id first unless it is 0. */
internal class TrackColumns(
    val syncId: Long,
    val remoteId: Long,
    val libraryId: Long?,
    val title: String,
    val lastChapterRead: Double,
    val totalChapters: Long,
    val status: Long,
    val score: Double,
    val remoteUrl: String,
    val startDate: Long,
    val finishDate: Long,
    val private: Boolean,
) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "syncId" to JsonPrimitive(syncId),
                "remoteId" to JsonPrimitive(remoteId),
                "libraryId" to jsonLong(libraryId),
                "title" to JsonPrimitive(title),
                "lastChapterRead" to JsonPrimitive(lastChapterRead),
                "totalChapters" to JsonPrimitive(totalChapters),
                "status" to JsonPrimitive(status),
                "score" to JsonPrimitive(score),
                "remoteUrl" to JsonPrimitive(remoteUrl),
                "startDate" to JsonPrimitive(startDate),
                "finishDate" to JsonPrimitive(finishDate),
                "private" to JsonPrimitive(private),
            ),
        )
}

internal fun trackColumns(record: JsonObject): TrackColumns {
    val legacy = record.number("mediaIdInt")
    return TrackColumns(
        syncId = record.number("syncId"),
        remoteId = if (legacy != 0L) legacy else record.number("mediaId"),
        libraryId = record.nullableLong("libraryId"),
        title = record.text("title").orEmpty(),
        lastChapterRead = record.real("lastChapterRead"),
        totalChapters = record.number("totalChapters"),
        status = record.number("status"),
        score = record.real("score"),
        remoteUrl = record.text("trackingUrl").orEmpty(),
        startDate = record.number("startedReadingDate"),
        finishDate = record.number("finishedReadingDate"),
        private = record.flag("private"),
    )
}

internal fun trackColumns(json: JsonObject, fromColumns: Boolean): TrackColumns =
    if (!fromColumns) trackColumns(json) else TrackColumns(
        json.number("syncId"), json.number("remoteId"), json.nullableLong("libraryId"), json.text("title").orEmpty(),
        json.real("lastChapterRead"), json.number("totalChapters"), json.number("status"), json.real("score"),
        json.text("remoteUrl").orEmpty(), json.number("startDate"), json.number("finishDate"), json.flag("private"),
    )

/** A manga row with every column the way back writes again. */
internal class MangaRowValues(
    val source: Long,
    val url: String,
    val artist: String?,
    val author: String?,
    val description: String?,
    val genre: List<String>?,
    val title: String,
    val status: Long,
    val thumbnailUrl: String?,
    val favorite: Boolean,
    val lastUpdate: Long?,
    val nextUpdate: Long?,
    val initialized: Boolean,
    val viewer: Long,
    val chapterFlags: Long,
    val coverLastModified: Long,
    val dateAdded: Long,
    val filteredScanlators: String?,
    val updateStrategy: UpdateStrategy,
    val calculateInterval: Long,
    val lastModifiedAt: Long,
    val favoriteModifiedAt: Long?,
    val version: Long,
    val isSyncing: Boolean,
    val notes: String,
    val memo: JsonObject,
) {
    val asJson: JsonObject
        get() = JsonObject(
            mapOf(
                "source" to JsonPrimitive(source),
                "url" to JsonPrimitive(url),
                "artist" to jsonText(artist),
                "author" to jsonText(author),
                "description" to jsonText(description),
                "genre" to (genre?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull),
                "title" to JsonPrimitive(title),
                "status" to JsonPrimitive(status),
                "thumbnailUrl" to jsonText(thumbnailUrl),
                "favorite" to JsonPrimitive(favorite),
                "lastUpdate" to jsonLong(lastUpdate),
                "nextUpdate" to jsonLong(nextUpdate),
                "initialized" to JsonPrimitive(initialized),
                "viewer" to JsonPrimitive(viewer),
                "chapterFlags" to JsonPrimitive(chapterFlags),
                "coverLastModified" to JsonPrimitive(coverLastModified),
                "dateAdded" to JsonPrimitive(dateAdded),
                "filteredScanlators" to jsonText(filteredScanlators),
                "updateStrategy" to JsonPrimitive(updateStrategy.ordinal),
                "calculateInterval" to JsonPrimitive(calculateInterval),
                "lastModifiedAt" to JsonPrimitive(lastModifiedAt),
                "favoriteModifiedAt" to jsonLong(favoriteModifiedAt),
                "version" to JsonPrimitive(version),
                "isSyncing" to JsonPrimitive(isSyncing),
                "notes" to JsonPrimitive(notes),
                "memo" to JsonPrimitive(memo.toString()),
            ),
        )
}

internal fun mangaRowValues(json: JsonObject): MangaRowValues {
    val memo = json.field("memo")
    return MangaRowValues(
        source = json.number("source"),
        url = json.text("url").orEmpty(),
        artist = json.text("artist"),
        author = json.text("author"),
        description = json.text("description"),
        genre = json.field("genre")?.let { json.texts("genre") },
        title = json.text("title").orEmpty(),
        status = json.number("status"),
        thumbnailUrl = json.text("thumbnailUrl"),
        favorite = json.isFavorite(),
        lastUpdate = json.nullableLong("lastUpdate"),
        nextUpdate = json.nullableLong("nextUpdate"),
        initialized = json.flag("initialized"),
        viewer = json.number("viewer"),
        chapterFlags = json.number("chapterFlags"),
        coverLastModified = json.number("coverLastModified"),
        dateAdded = json.number("dateAdded"),
        filteredScanlators = json.text("filteredScanlators"),
        updateStrategy = UpdateStrategy.entries.getOrElse(json.number("updateStrategy").toInt()) { UpdateStrategy.ALWAYS_UPDATE },
        calculateInterval = json.number("calculateInterval"),
        lastModifiedAt = json.number("lastModifiedAt"),
        favoriteModifiedAt = json.nullableLong("favoriteModifiedAt"),
        version = json.number("version"),
        isSyncing = json.flag("isSyncing"),
        notes = json.text("notes").orEmpty(),
        memo = when (memo) {
            null -> MemoColumnAdapter.decode(JsonObject(emptyMap()).toString().toByteArray())
            is JsonObject -> memo
            else -> MemoColumnAdapter.decode(json.text("memo").orEmpty().toByteArray())
        },
    )
}

/**
 * The library entry of [title]: its state over the [header] of its main source. An old app counts the changes of a merged
 * title on the merged entry, so the title is at least as new as that one.
 */
internal fun shownAs(title: GraphTitle, header: JsonObject): Manga {
    val shown = recordOf(ProtoMessage.MANGA.canonical(JsonObject(header.without(STATE_FIELDS) + title.state)).withObjectMemo()).getMangaImpl()
    return shown.copy(version = maxOf(shown.version, title.wrapper?.header?.number("version") ?: 0L))
}
