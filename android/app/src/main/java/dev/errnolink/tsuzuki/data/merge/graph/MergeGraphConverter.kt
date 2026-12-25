package dev.errnolink.tsuzuki.data.merge.graph

import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.EDGE
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.MANGA
import exh.source.MERGED_SOURCE_ID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Old merged state to the new graph. Pure, not called from the app, rules in docs/neko-merge/CONTRACT.md.
 *
 * @param owners owner choices this device already made, by the key of the old merged title (O1).
 */
internal fun convertMerges(backup: JsonObject, owners: Map<OriginKey, OriginKey> = emptyMap()): MergeGraph =
    MergeReader(ProtoMessage.BACKUP.canonical(backup), owners).read()

private const val MANIFEST = "tsuzukiMerge"
private const val MANIFEST_VERSION = 1L
private const val NATIVE = "native"
private const val GENERATION = "generation"

private val INFO_FIELDS = listOf("title", "artist", "author", "description", "genre", "status", "thumbnailUrl")
private val CUSTOM_FIELDS = listOf(
    "customTitle", "customArtist", "customAuthor", "customDescription", "customGenre", "customThumbnailUrl", "customStatus", "notes",
)
private val SETTING_FIELDS = listOf("viewer", "viewer_flags", "chapterFlags", "excludedScanlators")
private val STATE_FIELDS = listOf("favorite", "dateAdded", "categories") + INFO_FIELDS + CUSTOM_FIELDS + SETTING_FIELDS
private val PART_FIELDS = listOf("favorite", "categories")

/** What an old app may change while the title is away: refreshed text and categories count, the rest is held for review. */
private val FROM_FILE = INFO_FIELDS + "categories"
private val EDGE_FIELDS =
    setOf("mangaSourceId", "mangaUrl", "isInfoManga", "getChapterUpdates", "downloadChapters", "chapterPriority")
private val FILLED_TRACKER_FIELDS = listOf("score", "startedReadingDate", "finishedReadingDate", "libraryId")
private val REVIEW_ORDER = listOf("severalFavorites", "weakOwner", "severalInfo", "trackers", "recovery", "peer")
private val QUARANTINE_ORDER = listOf("sharedPart", "nestedParent", "unusableEdge", "noParts", "newerManifest", "parentMissing")

private fun JsonObject.number(name: String) = this[name]?.jsonPrimitive?.long ?: 0L
private fun JsonObject.real(name: String) = this[name]?.jsonPrimitive?.content?.toFloat() ?: 0f
private fun JsonObject.flag(name: String) = this[name]?.jsonPrimitive?.boolean ?: false
private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content.orEmpty()
private fun JsonObject.items(name: String) = this[name]?.jsonArray?.map { it.jsonObject }.orEmpty()
private fun JsonObject.isFavorite() = this["favorite"]?.jsonPrimitive?.boolean ?: true
private fun JsonObject.key() = OriginKey(number("source"), text("url"))
private fun JsonObject.part() = OriginKey(number("mangaSourceId"), text("mangaUrl"))
private fun JsonObject.only(names: Collection<String>) = JsonObject(filterKeys { it in names })
private fun JsonObject.without(names: Collection<String>) = JsonObject(filterKeys { it !in names })
private fun JsonObject.with(vararg values: Pair<String, JsonElement?>) =
    JsonObject(this - values.map { it.first }.toSet() + values.mapNotNull { (name, value) -> value?.let { name to it } })
private fun JsonElement?.isPresent() = when (this) {
    null -> false
    is JsonArray -> isNotEmpty()
    is JsonPrimitive -> content.isNotEmpty() && (isString || content.toDoubleOrNull() != 0.0)
    else -> true
}
private fun List<JsonObject>.array() = JsonArray(this)
private fun json(text: String) = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
private fun headerOf(record: JsonObject) = record.without(
    listOf("chapters", "history", "tracking") + if (record.number("source") == MERGED_SOURCE_ID) listOf("mergedMangaReferences") else emptyList(),
)

/** `state` always says whether the title is a favourite; everything else is spelled as in a record. */
private fun stateOf(fields: JsonObject) =
    MANGA.canonical(fields.only(STATE_FIELDS)).with("favorite" to JsonPrimitive(fields.isFavorite()))

private fun withoutMergeUrl(edge: JsonObject, parent: OriginKey) =
    if (edge.text("mergeUrl").let { it.isEmpty() || it == parent.url }) edge.without(listOf("mergeUrl")) else edge

/** The parent the old shape of this title needs, or null for a title of one listing. */
private fun GraphTitle.parentKey(): OriginKey? = wrapper?.key
    ?: OriginKey(MERGED_SOURCE_ID, owner.url).takeIf { origins.any { it.role == Role.attached || it.role == Role.pending } }

private class Manifest(val raw: JsonElement, val version: Long, val title: GraphTitle?, val memo: String?, val native: Boolean = false) {
    val owner: OriginKey? = title?.owner ?: runCatching {
        GraphJson.decodeFromJsonElement(OriginKey.serializer(), raw.jsonObject.getValue("title").jsonObject.getValue("owner"))
    }.getOrNull()
}

private fun manifestOf(record: JsonObject): Manifest? {
    val raw = json(record.text("memo"))?.get(MANIFEST) ?: return null
    val content = raw as? JsonObject ?: return Manifest(raw, 0, null, null)
    val version = runCatching { content.number("v") }.getOrDefault(0)
    val title = content["title"]?.takeIf { version == MANIFEST_VERSION }?.let {
        runCatching { GraphJson.decodeFromJsonElement(GraphTitle.serializer(), it) }.getOrNull()
    }
    val native = (content[NATIVE] as? JsonPrimitive)?.content == "true"
    return Manifest(raw, version, title, (content["memo"] as? JsonPrimitive)?.content, native)
}

private fun withoutManifest(record: JsonObject, original: String? = null): JsonObject {
    val memo = json(record.text("memo")) ?: return record
    val rest = memo.without(listOf(MANIFEST))
    val text = original?.takeIf { json(it).let { old -> old == null || old == rest } } ?: rest.toString()
    return if (rest.size == memo.size) record else MANGA.canonical(record.with("memo" to JsonPrimitive(text)))
}

private fun releasesOf(record: JsonObject): Pair<List<Release>, List<JsonObject>> {
    val history = record.items("history").groupBy { it.text("url") }
    val chapters = record.items("chapters").groupBy { it.text("url") }
    val releases = chapters.map { (url, rows) ->
        val base = rows.maxWith(compareBy({ it.flag("read") }, { it.number("lastPageRead") }, { it.number("version") }))
        val chapter = if (rows.any { it.flag("bookmark") }) base.with("bookmark" to JsonPrimitive(true)) else base
        val sessions = history[url].orEmpty()
        val session = foldSessions(sessions)
        Release(chapter, session, rows.filter { it != chapter }, sessions.filter { it != session })
    }
    val orphans = history.filterKeys { it !in chapters }.values.flatten()
    return releases.sortedWith { a, b -> compareUrls(a.chapter.text("url"), b.chapter.text("url")) } to
        orphans.sortedWith { a, b -> compareUrls(a.text("url"), b.text("url")) }
}

/** What the file says of a release together with the row its manifest kept (M5): reading never goes down. */
private fun Release.withStored(old: Release): Release {
    fun place(row: JsonObject) = (if (row.flag("read")) 1L else 0L) to row.number("lastPageRead")
    val further = compareValuesBy(old.chapter, chapter, { place(it).first }, { place(it).second }) > 0
    val marked = old.chapter.flag("bookmark") && !chapter.flag("bookmark")
    val result = if (!further && !marked) chapter else ProtoMessage.CHAPTER.canonical(
        chapter.with(
            "read" to JsonPrimitive((if (further) old else this).chapter.flag("read")),
            "lastPageRead" to JsonPrimitive((if (further) old else this).chapter.number("lastPageRead")),
            "bookmark" to JsonPrimitive(chapter.flag("bookmark") || old.chapter.flag("bookmark")),
        ),
    )
    val session = foldSessions(listOfNotNull(history, old.history))
    return Release(
        chapter = result,
        history = session,
        chapterVariants = old.chapterVariants.and(chapterVariants + chapter).filter { it != result },
        historyVariants = old.historyVariants.and(historyVariants + listOfNotNull(history)).filter { it != session },
    )
}

/** The variants already kept stay as they are, equal rows too; only what is new to them joins. */
private fun List<JsonObject>.and(added: List<JsonObject>) = this + added.distinct().filter { it !in this }

/** R6: the latest time and the longest duration. */
private fun foldSessions(sessions: List<JsonObject>): JsonObject? = sessions.maxByOrNull { it.number("lastRead") }?.let { latest ->
    ProtoMessage.HISTORY.canonical(latest.with("readDuration" to JsonPrimitive(sessions.maxOf { it.number("readDuration") })))
}

private fun recoveryOf(parent: JsonObject?, origins: List<Origin>): List<Recovery> {
    if (parent == null) return emptyList()
    val chapters = parent.items("chapters").groupBy { it.text("url") }
    val history = parent.items("history").groupBy { it.text("url") }
    return (chapters.keys + history.keys).sortedWith(::compareUrls).map { url ->
        Recovery(
            url = url,
            chapters = chapters[url].orEmpty(),
            history = history[url].orEmpty(),
            candidates = origins.filter { origin -> origin.releases.any { it.chapter.text("url") == url } }.map { it.key },
        )
    }
}

private fun JsonObject.remoteId() = number("mediaId").takeIf { it != 0L } ?: number("mediaIdInt")

private fun sameTarget(first: JsonObject, second: JsonObject): Boolean {
    val ids = first.remoteId() to second.remoteId()
    if (ids.first != 0L && ids.second != 0L) return ids.first == ids.second
    return first.text("trackingUrl").isNotEmpty() && first.text("trackingUrl") == second.text("trackingUrl")
}

private fun trackersOf(records: List<TrackerRecord>): Pair<List<JsonObject>, List<Long>> {
    val blocked = mutableListOf<Long>()
    val active = records.map { it.record }.groupBy { it.number("syncId") }.toSortedMap().map { (service, rows) ->
        val same = rows.filterIndexed { index, row -> index == 0 || sameTarget(rows.first(), row) }
        val idsDiffer = rows.any { row ->
            row.number("mediaId") != 0L && row.number("mediaIdInt") != 0L && row.number("mediaId") != row.number("mediaIdInt")
        }
        val choices = FILLED_TRACKER_FIELDS.associateWith { name -> same.mapNotNull { row -> row[name]?.takeIf { it.isPresent() } }.distinct() }
        if (same.size < rows.size || idsDiffer || choices.values.any { it.size > 1 } || same.distinctBy { it.number("status") }.size > 1) {
            blocked += service
        }
        val merged = rows.first().with(
            "lastChapterRead" to JsonPrimitive(same.maxOf { it.real("lastChapterRead") }),
            "private" to JsonPrimitive(same.any { it.flag("private") }),
            *choices.map { (name, values) -> name to values.firstOrNull() }.toTypedArray(),
        )
        ProtoMessage.TRACKING.canonical(merged)
    }
    return active to blocked
}

private fun reviewOf(vararg marks: Pair<String, Boolean>) = REVIEW_ORDER.filter { name -> marks.any { it.first == name && it.second } }

private class MergeReader(private val backup: JsonObject, private val owners: Map<OriginKey, OriginKey>) {

    private class Part(val key: OriginKey, val edge: JsonObject, val record: JsonObject?)

    private val originals = backup.items("backupManga").groupBy { it.key() }
    private val folded = originals.mapValues { fold(it.value) }
    private val losers = originals.mapValues { (_, records) -> byStrength(records).drop(1) }
    private val parents = folded.filterKeys { it.source == MERGED_SOURCE_ID }
    private val manifests = folded.filterKeys { it.source != MERGED_SOURCE_ID }
        .mapNotNull { (key, record) -> manifestOf(record)?.let { key to it } }.toMap()
    private val edgeParts = parents.values.flatMapTo(hashSetOf()) { parent -> partEdges(parent).map { it.part() } }

    private fun byStrength(records: List<JsonObject>) =
        records.sortedWith(compareByDescending<JsonObject> { it.number("version") }.thenByDescending { it.number("lastModifiedAt") })

    private fun fold(records: List<JsonObject>): JsonObject {
        if (records.size == 1) return records.single()
        val ordered = byStrength(records)
        val lists = listOf("chapters", "history", "tracking", "mergedMangaReferences")
            .map { name -> name to ordered.flatMap { it.items(name) }.array() }
        val categories = ordered.flatMap { it["categories"]?.jsonArray.orEmpty() }.distinct()
        return MANGA.canonical(
            ordered.first().with(
                "favorite" to JsonPrimitive(records.any { it.isFavorite() }),
                "categories" to JsonArray(categories),
                *lists.toTypedArray(),
            ),
        )
    }

    private fun isSelf(parent: OriginKey, edge: JsonObject) =
        edge.number("mangaSourceId") == MERGED_SOURCE_ID && (edge.text("mangaUrl") == parent.url || edge.part() !in parents)

    private fun partEdges(parent: JsonObject) = parent.items("mergedMangaReferences").filterNot { isSelf(parent.key(), it) }

    /** A manifest that may be followed: carried by its owner, with the parent it needs in the file. The native form (W1) needs none. */
    private fun usable(key: OriginKey): GraphTitle? = manifests[key]?.title?.takeIf { title ->
        title.owner == key && title.origins.firstOrNull()?.key == key && title.parentKey().let { if (it == null || isNative(key)) key !in edgeParts else it in parents }
    }

    private fun isNative(key: OriginKey) = manifests[key]?.native == true

    private fun misses(key: OriginKey): Boolean {
        if (isNative(key)) return false
        val title = manifests[key]?.title ?: return false
        return title.owner == key && key !in edgeParts && title.parentKey()?.let { it !in parents } == true
    }

    fun read(): MergeGraph {
        // Everything one parent, edge or manifest ties together is judged together.
        val links = hashMapOf<OriginKey, OriginKey>()
        fun root(key: OriginKey): OriginKey {
            var current = key
            while (true) current = links[current]?.takeIf { it != current } ?: return current
        }
        fun join(first: OriginKey, second: OriginKey) {
            val roots = root(first) to root(second)
            if (roots.first != roots.second) links[roots.first] = roots.second
        }

        val claims = hashMapOf<OriginKey, MutableSet<OriginKey>>()
        val reasons = mutableListOf<Pair<OriginKey, String>>()
        parents.forEach { (key, parent) ->
            partEdges(parent).forEach { edge ->
                join(key, edge.part())
                claims.getOrPut(edge.part()) { mutableSetOf() }.add(key)
                if (edge.number("mangaSourceId") == MERGED_SOURCE_ID) reasons += key to "nestedParent"
                if (edge.text("mangaUrl").isEmpty()) reasons += key to "unusableEdge"
            }
        }
        manifests.forEach { (key, manifest) ->
            if (manifest.version > MANIFEST_VERSION) reasons += key to "newerManifest"
            val missing = misses(key)
            if (missing) reasons += key to "parentMissing"
            val title = usable(key) ?: manifest.title?.takeIf { missing } ?: return@forEach
            val holder = title.parentKey()?.takeUnless { isNative(key) } ?: key
            title.origins.forEach { origin ->
                join(holder, origin.key)
                claims.getOrPut(origin.key) { mutableSetOf() }.add(holder)
            }
        }
        claims.forEach { (part, holders) -> if (holders.size > 1) reasons += part to "sharedPart" }

        val retired = mutableListOf<JsonObject>()
        val titles = mutableListOf<GraphTitle>()
        val quarantine = mutableListOf<Quarantine>()
        folded.keys.sorted().groupBy(::root).forEach { (root, keys) ->
            val parent = keys.firstOrNull { it.source == MERGED_SOURCE_ID }
            val found = reasons.filter { root(it.first) == root }.mapTo(mutableSetOf()) { it.second }
            if (parent != null && found.isEmpty() && keys.size == 1 && partEdges(parents.getValue(parent)).isEmpty()) {
                val record = parents.getValue(parent)
                val state = listOf("chapters", "history", "tracking", "categories")
                if (!record.isFavorite() && state.none { it in record }) {
                    retired += originals.getValue(parent)
                    return@forEach
                }
                found += "noParts"
            }
            if (found.isNotEmpty()) {
                quarantine += Quarantine(QUARANTINE_ORDER.first { it in found }, keys.flatMap { originals.getValue(it) })
                return@forEach
            }
            val title = title(keys, parent)
            titles += title
            // A listing an old app attached while the title was away stays whole, as a title of its own.
            val placed = title.origins.mapTo(hashSetOf()) { it.key }
            keys.filter { it != parent && it !in placed }.forEach { titles += title(listOf(it), null) }
        }
        return MergeGraph(
            titles = titles.sortedBy { it.owner },
            retired = retired,
            quarantine = quarantine.sortedBy { it.records.first().key() },
            rest = backup.without(listOf("backupManga")),
        )
    }

    private fun title(keys: List<OriginKey>, parent: OriginKey?): GraphTitle {
        val followed = keys.firstOrNull { key ->
            key.source != MERGED_SOURCE_ID && usable(key)?.let { it.parentKey().takeUnless { isNative(key) } == parent } == true
        }
        val title = followed?.let { rebuild(usable(it)!!, parent) } ?: fresh(keys, parent)
        val extra = (title.origins.map { it.key } + listOfNotNull(parent)).flatMap { key ->
            val stale = manifests[key]?.takeIf { key != followed }?.let { Conflict("manifest", key, lost = it.raw) }
            losers[key].orEmpty().map { Conflict("duplicateRecord", key, lost = headerOf(it)) } + listOfNotNull(stale)
        }
        return title.copy(conflicts = title.conflicts + extra.filter { it !in title.conflicts })
    }

    private fun parts(parent: OriginKey): Pair<List<Part>, List<Conflict>> {
        val conflicts = mutableListOf<Conflict>()
        val parts = partEdges(parents.getValue(parent)).groupBy { it.part() }.map { (key, edges) ->
            val ordered = edges.sortedWith(compareByDescending<JsonObject> { it.flag("isInfoManga") }.thenBy { it.number("chapterPriority") })
            ordered.drop(1).forEach { conflicts += Conflict("duplicateEdge", key, lost = it) }
            Part(key, ordered.first(), folded[key]?.let { withoutManifest(it) })
        }
        return parts.sortedWith(compareBy({ it.edge.number("chapterPriority") }, { it.key })) to conflicts.sortedBy { it.from }
    }

    private fun fresh(keys: List<OriginKey>, parent: OriginKey?): GraphTitle {
        if (parent == null) {
            val key = keys.single()
            val record = withoutManifest(folded.getValue(key))
            val edge = JsonObject(mapOf("getChapterUpdates" to JsonPrimitive(true), "downloadChapters" to JsonPrimitive(true)))
            return assemble(null, listOf(Part(key, edge, record)), key, emptyList(), emptyList())
        }
        val (parts, conflicts) = parts(parent)
        val marks = mutableListOf<String>()
        val decided = owners[parent]?.takeIf { key -> parts.any { it.key == key } }
            ?: parts.firstNotNullOfOrNull { part -> manifests[part.key]?.owner?.takeIf { key -> parts.any { it.key == key } } }
        val favorites = parts.filter { it.record?.isFavorite() == true }
        val candidates = if (favorites.size > 1) favorites else parts
        if (favorites.size > 1) marks += "severalFavorites"
        val owner = decided
            ?: favorites.singleOrNull()?.key
            ?: candidates.singleOrNull { it.key.url == parent.url }?.key
            ?: candidates.singleOrNull { it.edge.flag("isInfoManga") }?.key
            ?: candidates.first().key.also { if (candidates.size > 1) marks += "weakOwner" }
        return assemble(parents.getValue(parent), parts, owner, conflicts, marks)
    }

    private fun assemble(parent: JsonObject?, sorted: List<Part>, owner: OriginKey, found: List<Conflict>, marks: List<String>): GraphTitle {
        val parts = sorted.filter { it.key == owner } + sorted.filter { it.key != owner }
        val parentKey = parent?.key()
        val conflicts = found.toMutableList()
        val selfEdges = parent?.items("mergedMangaReferences").orEmpty().filter { isSelf(parentKey!!, it) }
        selfEdges.drop(1).forEach { conflicts += Conflict("selfEdge", parentKey!!, lost = it) }

        val informing = sorted.filter { it.edge.flag("isInfoManga") }
        val info = informing.firstOrNull()?.key ?: owner
        informing.drop(1).forEach { conflicts += Conflict("infoOrigin", it.key, lost = it.edge.without(listOf("mangaSourceId", "mangaUrl"))) }

        val origins = parts.map { part ->
            val (releases, orphans) = part.record?.let(::releasesOf) ?: (emptyList<Release>() to emptyList())
            Origin(
                key = part.key,
                role = if (part.key == owner) Role.primary else if (part.record == null) Role.pending else Role.attached,
                update = part.edge.flag("getChapterUpdates"),
                download = part.edge.flag("downloadChapters"),
                priority = part.edge.number("chapterPriority"),
                edgeExtra = if (parentKey == null) JsonObject(emptyMap()) else withoutMergeUrl(part.edge, parentKey).without(EDGE_FIELDS),
                header = part.record?.let(::headerOf),
                releases = releases,
                orphanHistory = orphans,
            )
        }

        val records = listOfNotNull(parent) + parts.mapNotNull { it.record }
        val main = parts.first().record
        val state = if (parent == null) {
            stateOf(main!!)
        } else {
            val source = parts.first { it.key == info }.record
            fun pick(names: List<String>, from: List<JsonObject?>) = names.mapNotNull { name ->
                from.firstNotNullOfOrNull { record -> record?.get(name)?.takeIf { it.isPresent() } }?.let { name to it }
            }
            val added = parent.takeIf { it.isFavorite() }?.number("dateAdded")?.takeIf { it > 0 }
                ?: main?.takeIf { it.isFavorite() }?.number("dateAdded")?.takeIf { it > 0 }
                ?: records.map { it.number("dateAdded") }.filter { it > 0 }.minOrNull() ?: 0
            val categories = records.flatMap { it["categories"]?.jsonArray.orEmpty() }.distinct().sortedBy { it.jsonPrimitive.long }
            stateOf(
                JsonObject(
                    parent.only(SETTING_FIELDS) + pick(INFO_FIELDS, listOf(parent, source, main)) + pick(CUSTOM_FIELDS, listOf(parent, main)) +
                        mapOf(
                            "favorite" to JsonPrimitive(records.any { it.isFavorite() }),
                            "dateAdded" to JsonPrimitive(added),
                            "categories" to JsonArray(categories),
                        ),
                ),
            )
        }
        CUSTOM_FIELDS.forEach { name ->
            records.forEach { record ->
                val value = record[name]
                if (value.isPresent() && value != state[name]) conflicts += Conflict(name, record.key(), state[name], value!!)
            }
        }

        val trackerRecords = records.flatMap { record -> record.items("tracking").map { TrackerRecord(record.key(), it) } }
        val (trackers, blocked) = trackersOf(trackerRecords)
        val recovery = recoveryOf(parent, origins)
        return GraphTitle(
            owner = owner,
            state = state,
            infoOrigin = info,
            sortMode = selfEdges.firstOrNull()?.number("chapterSortMode") ?: 0,
            trackers = trackers,
            trackerRecords = trackerRecords,
            blockedTrackers = blocked,
            origins = origins,
            wrapper = parent?.let { record ->
                val self = selfEdges.firstOrNull()?.let { withoutMergeUrl(it, parentKey!!).without(listOf("chapterSortMode")) }
                Wrapper(parentKey!!, headerOf(record), self)
            },
            recovery = recovery,
            conflicts = conflicts,
            review = reviewOf(
                "severalFavorites" to ("severalFavorites" in marks),
                "weakOwner" to ("weakOwner" in marks),
                "severalInfo" to (informing.size > 1),
                "trackers" to blocked.isNotEmpty(),
                "recovery" to recovery.isNotEmpty(),
            ),
        )
    }

    /** M5 and M6: the title as the manifest describes it, filled with what the file holds now. */
    private fun rebuild(known: GraphTitle, parent: OriginKey?): GraphTitle {
        val file = parent?.let(parents::getValue)
        val carrier = file ?: folded.getValue(known.owner)
        val native = isNative(known.owner)
        fun undo(header: JsonObject, was: JsonObject, names: List<String>) = MANGA.canonical(JsonObject(header.without(names) + was.only(names)))

        val origins = known.origins.map { origin ->
            // No record says nothing about reading: a delta leaves out what did not change.
            val stored = folded[origin.key] ?: return@map origin.copy(header = null, releases = emptyList())
            val record = withoutManifest(stored, manifests[origin.key]?.memo?.takeIf { origin.key == known.owner })
            val names = if (parent == null && origin.role == Role.primary) STATE_FIELDS else PART_FIELDS
            // The native form writes an owner without a record of its own too, only to carry the state.
            val carried = if (native && origin.role == Role.primary) STATE_FIELDS + "memo" else listOf("favorite")
            val header = origin.header?.let { undo(headerOf(record), it, names) }
                ?: headerOf(record).takeIf { it.without(listOf("source", "url") + carried).isNotEmpty() }
            // A release the file no longer has comes back as the manifest kept it: missing never means removed.
            val kept = origin.releases.associateBy { it.chapter.text("url") }
            val (releases, orphans) = releasesOf(record)
            val present = releases.mapTo(hashSetOf()) { it.chapter.text("url") }
            val sessions = orphans.groupBy { it.text("url") }
            val revived = kept.filterKeys { it !in present }.map { (url, old) ->
                val loose = sessions[url].orEmpty()
                val session = foldSessions(listOfNotNull(old.history) + loose)
                old.copy(history = session, historyVariants = old.historyVariants.and(loose.filter { it != session }))
            }
            origin.copy(
                role = if (origin.role == Role.pending && header != null) Role.attached else origin.role,
                header = header,
                releases = (
                    releases.map { release -> kept[release.chapter.text("url")]?.let(release::withStored) ?: release } + revived
                    ).sortedWith { a, b -> compareUrls(a.chapter.text("url"), b.chapter.text("url")) },
                orphanHistory = orphans.filter { it.text("url") !in kept },
            )
        }

        // An app that knows this contract changes the title itself: its record is the state and nothing is a peer's doing.
        if (native) {
            return known.copy(state = stateOf(carrier), trackers = carrier.items("tracking"), origins = origins)
        }

        // An old app can only move a tracker forward here.
        val sent = carrier.items("tracking")
        val trackers = known.trackers.map { active ->
            val row = sent.firstOrNull { it.number("syncId") == active.number("syncId") && sameTarget(it, active) } ?: return@map active
            ProtoMessage.TRACKING.canonical(
                active.with(
                    "lastChapterRead" to JsonPrimitive(maxOf(active.real("lastChapterRead"), row.real("lastChapterRead"))),
                    "totalChapters" to JsonPrimitive(maxOf(active.number("totalChapters"), row.number("totalChapters"))),
                ),
            )
        }
        val recovery = recoveryOf(file, origins)
        val title = known.copy(
            state = stateOf(JsonObject(known.state.without(FROM_FILE) + carrier.only(FROM_FILE))),
            trackers = trackers,
            origins = origins,
            wrapper = known.wrapper?.let { it.copy(header = undo(headerOf(file!!), it.header, STATE_FIELDS)) },
            recovery = recovery,
        )

        val peer = mutableListOf<Conflict>()
        // The stored text wins over an entry an old app added to a memo that is no object.
        val memo = manifests[known.owner]?.memo
        if (memo != null && json(memo) == null) {
            val added = json(folded.getValue(known.owner).text("memo")).orEmpty() - MANIFEST
            if (added.isNotEmpty()) peer += Conflict("peer:memo", known.owner, JsonPrimitive(memo), JsonObject(added))
        }
        val expected = title.records(withManifest = false).associateBy { it.key() }
        fun compare(record: JsonObject, name: String, normal: (JsonElement?) -> Any? = { it }) {
            val wanted = expected[record.key()]?.get(name)
            if (normal(record[name]) == normal(wanted)) return
            peer += Conflict("peer:" + if (name == "mergedMangaReferences") "edges" else name, record.key(), wanted, record[name] ?: missing(name))
        }
        val asSet: (JsonElement?) -> Any? = { value -> (value as? JsonArray).orEmpty().toSet() }
        (STATE_FIELDS - FROM_FILE.toSet()).forEach { compare(carrier, it) }
        // A tracker row that is only behind is no choice to hold.
        compare(carrier, "tracking") { value ->
            (value as? JsonArray).orEmpty().map { it.jsonObject.without(listOf("lastChapterRead", "totalChapters")) }.toSet()
        }
        if (file != null) {
            compare(file, "mergedMangaReferences") { value ->
                (value as? JsonArray).orEmpty().map { withoutMergeUrl(it.jsonObject, parent) }.toSet()
            }
        }
        origins.mapNotNull { folded[it.key] }.filter { it !== carrier }.forEach { record ->
            compare(record, "favorite")
            compare(record, "categories", asSet)
            compare(record, "tracking", asSet)
        }
        val conflicts = known.conflicts + peer.filter { it !in known.conflicts }
        return title.copy(
            conflicts = conflicts,
            review = REVIEW_ORDER.filter {
                when (it) {
                    "recovery" -> recovery.isNotEmpty()
                    "peer" -> peer.isNotEmpty() || it in known.review
                    else -> it in known.review
                }
            },
        )
    }

    private fun missing(name: String): JsonElement = when (name) {
        "favorite" -> JsonPrimitive(true)
        "dateAdded", "viewer", "chapterFlags", "customStatus" -> JsonPrimitive(0L)
        "categories", "tracking", "mergedMangaReferences", "customGenre", "excludedScanlators" -> JsonArray(emptyList())
        else -> JsonPrimitive("")
    }
}

/** The new graph in the shape an old app reads (section 9). */
internal fun projectMerges(graph: MergeGraph): Projection {
    val taken = (
        graph.titles.mapNotNull { it.wrapper?.key } + (graph.retired + graph.quarantine.flatMap { it.records }).map { it.key() }
        ).toSet()
    val made = graph.titles.filter { it.wrapper == null }.mapNotNull { it.parentKey() }.groupingBy { it }.eachCount()
    val (blocked, titles) = graph.titles.partition { title ->
        title.wrapper == null && title.parentKey().let { it != null && (it in taken || made.getValue(it) > 1) }
    }
    val records = titles.flatMap { title ->
        val plain = title.origins.size == 1 && title.wrapper == null
        val bare = if (plain) title.records(withManifest = false) else null
        bare?.takeIf { convertMerges(JsonObject(mapOf("backupManga" to it.array()))).titles.singleOrNull() == title }
            ?: title.records(withManifest = true)
    } + graph.retired + graph.quarantine.flatMap { it.records }
    val backup = JsonObject(graph.rest + ("backupManga" to records.array()))
    return Projection(ProtoMessage.BACKUP.canonical(backup), blocked)
}

/**
 * A title in the native form (W1), for an app that knows this contract: one record per listing and no parent.
 * [riding] limits the listings beside the owner to those whose record travels.
 */
internal fun nativeRecords(title: GraphTitle, generation: Long, riding: Set<OriginKey>? = null): List<JsonObject> =
    title.records(withManifest = true, generation, riding)

private fun GraphTitle.records(withManifest: Boolean, generation: Long? = null, riding: Set<OriginKey>? = null): List<JsonObject> {
    val parentKey = if (generation == null) parentKey() else null
    val native = generation?.let { mapOf(NATIVE to JsonPrimitive(true), GENERATION to JsonPrimitive(it)) }.orEmpty()
    // A title taken out of the library everywhere keeps its records, without the heart.
    val left = generation != null && origins.all { it.role == Role.detached }
    val live = state.with("tracking" to trackers.array()).let { if (left) it.with("favorite" to JsonPrimitive(false)) else it }
    val parts = origins.mapNotNull { origin ->
        val primary = origin.role == Role.primary
        val filled = origin.header != null || origin.releases.isNotEmpty() || origin.orphanHistory.isNotEmpty()
        if (!primary && (if (riding == null) !filled else origin.key !in riding)) return@mapNotNull null
        val header = origin.header
            ?: JsonObject(mapOf("source" to JsonPrimitive(origin.key.source), "url" to JsonPrimitive(origin.key.url)))
        val memo = if (primary && withManifest) manifestMemo(header, parentKey, native) else header["memo"]
        val fields = if (primary && parentKey == null) {
            header.without(STATE_FIELDS) + live
        } else {
            header.without(PART_FIELDS) + ("favorite" to JsonPrimitive(false))
        }
        MANGA.canonical(
            JsonObject(fields).with(
                "memo" to memo,
                "chapters" to origin.releases.map { it.chapter }.array(),
                "history" to (origin.releases.mapNotNull { it.history } + origin.orphanHistory).array(),
            ),
        )
    }
    if (parentKey == null) return parts

    val self = wrapper?.selfEdge ?: JsonObject(
        mapOf(
            "mangaSourceId" to JsonPrimitive(MERGED_SOURCE_ID),
            "mangaUrl" to JsonPrimitive(parentKey.url),
            "chapterPriority" to JsonPrimitive(-1),
        ),
    ).takeIf { wrapper == null }
    fun parentUrl(edge: Map<String, JsonElement>) = if ("mergeUrl" in edge) edge else edge + ("mergeUrl" to JsonPrimitive(parentKey.url))
    val edges = listOfNotNull(self?.let { parentUrl(it + ("chapterSortMode" to JsonPrimitive(sortMode))) }) +
        origins.filter { it.role != Role.detached }.map { origin ->
            parentUrl(origin.edgeExtra) + mapOf(
                "mangaSourceId" to JsonPrimitive(origin.key.source),
                "mangaUrl" to JsonPrimitive(origin.key.url),
                "isInfoManga" to JsonPrimitive(origin.key == infoOrigin),
                "getChapterUpdates" to JsonPrimitive(origin.update),
                "downloadChapters" to JsonPrimitive(origin.download),
                "chapterPriority" to JsonPrimitive(origin.priority),
            )
        }
    val header = wrapper?.header ?: origins.first().header.orEmpty().minus(setOf("memo", "flatMetadata", ProtoMessage.UNKNOWN, "mergedMangaReferences"))
    val parent = JsonObject(header).without(STATE_FIELDS) + live + mapOf(
        "source" to JsonPrimitive(MERGED_SOURCE_ID),
        "url" to JsonPrimitive(parentKey.url),
        "chapters" to recovery.flatMap { it.chapters }.array(),
        "history" to recovery.flatMap { it.history }.array(),
        "mergedMangaReferences" to edges.map { EDGE.canonical(JsonObject(it)) }.array(),
    )
    return parts + MANGA.canonical(JsonObject(parent))
}

/** M1 and M2: the title without what the file itself says. In the native form no parent holds the rest of the wrapper and the recovery, so the manifest does. */
private fun GraphTitle.manifestMemo(header: JsonObject, parentKey: OriginKey?, native: Map<String, JsonElement> = emptyMap()): JsonPrimitive {
    val slim = copy(
        origins = origins.map { origin ->
            val names = if (parentKey == null && origin.role == Role.primary) STATE_FIELDS else PART_FIELDS
            origin.copy(
                header = origin.header?.only(names),
                releases = origin.releases.filter { it.chapterVariants.isNotEmpty() || it.historyVariants.isNotEmpty() },
                orphanHistory = emptyList(),
            )
        },
        wrapper = wrapper?.let { if (native.isEmpty()) it.copy(header = it.header.only(STATE_FIELDS)) else it },
        recovery = if (native.isEmpty()) emptyList() else recovery,
    )
    val content = native + mapOf(
        "v" to JsonPrimitive(MANIFEST_VERSION),
        "title" to GraphJson.encodeToJsonElement(GraphTitle.serializer(), slim),
    )
    val original = header.text("memo")
    val rest = json(original)
    val written = JsonObject(rest.orEmpty() + (MANIFEST to JsonObject(content)))
    val plain = withoutManifest(header.with("memo" to JsonPrimitive(written.toString()))).text("memo")
    if (plain == original) return JsonPrimitive(written.toString())
    return JsonPrimitive(
        JsonObject(rest.orEmpty() + (MANIFEST to JsonObject(content + ("memo" to JsonPrimitive(original))))).toString(),
    )
}

// ---- what the exchange reads and writes of a manifest, so that there is one reader and one writer -------------------

/** What a record's manifest says to the exchange. [title] is null when it can not be read. */
internal class CarriedManifest(val title: GraphTitle?, val native: Boolean, val generation: Long)

internal fun carriedManifest(record: JsonObject): CarriedManifest? = manifestOf(record)?.let { manifest ->
    val generation = ((manifest.raw as? JsonObject)?.get(GENERATION) as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
    CarriedManifest(manifest.title, manifest.native, generation.coerceAtLeast(0L))
}

/** One title in the old form, with [generation] in its manifest: a file has no other place for it. */
internal fun oldRecords(title: GraphTitle, generation: Long): List<JsonObject> = title.records(withManifest = true).map { record ->
    if (record.key() == title.owner) record.withManifestEntry { JsonObject(it + (GENERATION to JsonPrimitive(generation))) } else record
}

/** [record] with the manifest [carrier] has; what else its memo says stays. */
internal fun withManifestOf(record: JsonObject, carrier: JsonObject): JsonObject {
    val manifest = json(carrier.text("memo"))?.get(MANIFEST) ?: return record
    val memo = json(record.text("memo")).orEmpty() + (MANIFEST to manifest)
    return MANGA.canonical(record.with("memo" to JsonPrimitive(JsonObject(memo).toString())))
}

/** [title] without its reading, as a device remembers it between syncs. */
internal fun withoutReading(title: GraphTitle): GraphTitle =
    title.copy(origins = title.origins.map { it.copy(releases = emptyList(), orphanHistory = emptyList()) }, recovery = emptyList())

private fun JsonObject.withManifestEntry(change: (JsonObject) -> JsonObject): JsonObject {
    val memo = json(text("memo")) ?: return this
    val manifest = memo[MANIFEST] as? JsonObject ?: return this
    return with("memo" to JsonPrimitive(JsonObject(memo + (MANIFEST to change(manifest))).toString()))
}
