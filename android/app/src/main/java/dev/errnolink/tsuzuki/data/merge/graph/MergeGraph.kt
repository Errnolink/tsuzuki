package dev.errnolink.tsuzuki.data.merge.graph

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The graph of docs/neko-merge/CONTRACT.md, section 8. Nothing in the app uses it yet. */
@Serializable
internal data class MergeGraph(
    val titles: List<GraphTitle> = emptyList(),
    val retired: List<JsonObject> = emptyList(),
    val quarantine: List<Quarantine> = emptyList(),
    val rest: JsonObject = JsonObject(emptyMap()),
)

@Serializable
internal data class OriginKey(val source: Long, val url: String) : Comparable<OriginKey> {
    override fun compareTo(other: OriginKey): Int =
        source.compareTo(other.source).takeIf { it != 0 } ?: compareUrls(url, other.url)
}

internal fun compareUrls(first: String, second: String): Int {
    val a = first.encodeToByteArray()
    val b = second.encodeToByteArray()
    for (index in 0 until minOf(a.size, b.size)) {
        val order = a[index].toUByte().compareTo(b[index].toUByte())
        if (order != 0) return order
    }
    return a.size.compareTo(b.size)
}

@Serializable
internal data class GraphTitle(
    val owner: OriginKey,
    val state: JsonObject = JsonObject(emptyMap()),
    val infoOrigin: OriginKey,
    val sortMode: Long = 0,
    val trackers: List<JsonObject> = emptyList(),
    val trackerRecords: List<TrackerRecord> = emptyList(),
    val blockedTrackers: List<Long> = emptyList(),
    val origins: List<Origin> = emptyList(),
    val wrapper: Wrapper? = null,
    val recovery: List<Recovery> = emptyList(),
    val conflicts: List<Conflict> = emptyList(),
    val review: List<String> = emptyList(),
)

@Serializable
internal data class Wrapper(val key: OriginKey, val header: JsonObject, val selfEdge: JsonObject? = null)

@Serializable
internal enum class Role { primary, attached, pending, detached }

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class Origin(
    val key: OriginKey,
    @EncodeDefault val role: Role = Role.attached,
    val update: Boolean = false,
    val download: Boolean = false,
    val priority: Long = 0,
    val edgeExtra: JsonObject = JsonObject(emptyMap()),
    val header: JsonObject? = null,
    val releases: List<Release> = emptyList(),
    val orphanHistory: List<JsonObject> = emptyList(),
)

@Serializable
internal data class Release(
    val chapter: JsonObject,
    val history: JsonObject? = null,
    val chapterVariants: List<JsonObject> = emptyList(),
    val historyVariants: List<JsonObject> = emptyList(),
)

@Serializable
internal data class TrackerRecord(val from: OriginKey, val record: JsonObject)

@Serializable
internal data class Recovery(
    val url: String,
    val chapters: List<JsonObject> = emptyList(),
    val history: List<JsonObject> = emptyList(),
    val candidates: List<OriginKey> = emptyList(),
)

@Serializable
internal data class Conflict(val field: String, val from: OriginKey, val kept: JsonElement? = null, val lost: JsonElement)

@Serializable
internal data class Quarantine(val reason: String, val records: List<JsonObject>)

/** [blocked] titles have no safe old shape. Nothing of them is in [backup]. */
internal data class Projection(val backup: JsonObject, val blocked: List<GraphTitle>)

internal val GraphJson = Json {
    encodeDefaults = false
    explicitNulls = false
}
