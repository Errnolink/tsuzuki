package eu.kanade.tachiyomi.data.sync.merge

import dev.errnolink.tsuzuki.data.merge.graph.Conflict
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.Origin
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.CHAPTER
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.HISTORY
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.MANGA
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.TRACKING
import dev.errnolink.tsuzuki.data.merge.graph.Recovery
import dev.errnolink.tsuzuki.data.merge.graph.Release
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.data.merge.graph.compareUrls
import dev.errnolink.tsuzuki.data.merge.graph.convertMerges
import dev.errnolink.tsuzuki.data.merge.graph.nativeRecords
import dev.errnolink.tsuzuki.data.merge.graph.oldRecords
import dev.errnolink.tsuzuki.data.merge.graph.withManifestOf
import dev.errnolink.tsuzuki.data.merge.graph.withoutReading
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import exh.source.MERGED_SOURCE_ID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * A merged title as it arrived, with the generation its manifest names. With [ownState] its state is this device's, so
 * its category numbers are too.
 */
internal data class Arrived(val title: GraphTitle, val generation: Long, val ownState: Boolean = false)

/** What this device holds of a title: its generation, and the title when it is known. */
internal data class Known(val generation: Long, val title: GraphTitle?)

/** What this device holds of every merged title, by each of its keys, the owners it chose by parent key, and its plain listings. */
internal class HeldState(
    val byKey: Map<OriginKey, Known>,
    val owners: Map<OriginKey, OriginKey>,
    val plain: Map<OriginKey, BackupManga> = emptyMap(),
)

/** A staged answer: what goes to the store, and what to remember of the titles in it. */
internal data class Staged(val backup: Backup, val remembered: List<Arrived>)

/** Both sides of a file sync, agreed on every merged title, for the ordinary merge. */
internal data class Aligned(val local: Backup, val remote: Backup)

/**
 * The wire rules of docs/neko-merge/EXCHANGE.md as pure functions on backups. A record becomes a title, and a title
 * records, in `data/merge/graph` only. Nothing here runs while `NekoMergeExchange.ENABLED` is off.
 *
 * Only the records of merged titles are taken apart; every other title passes as the object it is, so a library of
 * 90,000 chapters does not become a tree.
 */
internal object MergeWire {

    const val PEER_TITLE = "peer:title"
    private const val MANIFEST_MARK = "\"tsuzukiMerge\""

    // ---- records -------------------------------------------------------------------------------

    fun record(manga: BackupManga): JsonObject = MANGA.decode(ProtoBuf.encodeToByteArray(BackupManga.serializer(), manga))

    fun manga(record: JsonObject): BackupManga = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), MANGA.encode(record))

    fun records(backup: Backup): List<JsonObject> = backup.backupManga.map(::record)

    fun key(record: JsonObject): OriginKey = OriginKey(record.number("source"), record.text("url"))

    private fun BackupManga.key() = OriginKey(source, url)

    private fun tree(records: List<JsonObject>) = JsonObject(mapOf("backupManga" to JsonArray(records)))

    fun keyText(key: OriginKey): String = "${key.source}|${key.url}"

    fun parseKey(text: String): OriginKey? = text.split('|', limit = 2).takeIf { it.size == 2 }?.let { (source, url) ->
        source.toLongOrNull()?.let { OriginKey(it, url) }
    }

    /** Every key a title is known by: its origins and its old merged title, whether it has one or would get one (P6). */
    fun keysOf(title: GraphTitle): Set<OriginKey> =
        title.origins.mapTo(linkedSetOf()) { it.key } + (title.wrapper?.key ?: OriginKey(MERGED_SOURCE_ID, title.owner.url))

    fun isMerged(title: GraphTitle): Boolean = title.wrapper != null || title.origins.size > 1

    /** The records a merged title is made of, and those of [also], as trees; every other record as it is. */
    private fun split(manga: List<BackupManga>, also: Set<OriginKey> = emptySet()): Pair<List<JsonObject>, List<BackupManga>> {
        val keys = also.toHashSet()
        manga.forEach { entry ->
            if (entry.source == MERGED_SOURCE_ID) {
                keys += entry.key()
                entry.mergedMangaReferences.forEach { keys += OriginKey(it.mangaSourceId, it.mangaUrl) }
            } else if (entry.memo.isNotEmpty() && MANIFEST_MARK in entry.memo.decodeToString()) {
                keys += entry.key()
                val thin = record(entry.copy(chapters = emptyList(), history = emptyList()))
                carriedManifest(thin)?.title?.let { keys += keysOf(it) }
            }
        }
        val (grouped, plain) = manga.partition { it.key() in keys }
        return grouped.map(::record) to plain
    }

    /** The merged titles of some records, the generation each carries, and the records that belong to none. */
    private fun read(records: List<JsonObject>, owners: Map<OriginKey, OriginKey>): Pair<List<Arrived>, List<JsonObject>> {
        val manifests = records.mapNotNull { record -> carriedManifest(record)?.let { key(record) to it } }.toMap()
        val titles = convertMerges(tree(records), owners).titles
            // Only the native form can say that a title was taken apart: then one origin and no parent is left.
            .filter { isMerged(it) || manifests[it.owner]?.native == true }
            .map { Arrived(it, manifests[it.owner]?.generation ?: 0L) }
        val placed = titles.flatMapTo(hashSetOf()) { keysOf(it.title) }
        return titles to records.filter { key(it) !in placed }
    }

    /** The merged titles in a body of either form. */
    fun titles(backup: Backup): List<Arrived> = read(split(backup.backupManga).first, emptyMap()).first

    // ---- what this device holds ----------------------------------------------------------------

    /**
     * @param local this device's merged titles with every record of theirs, in their stored form.
     * @param fences generations and titles kept between syncs, by owner key.
     */
    fun held(local: Backup, fences: Map<OriginKey, Known>, converted: (OriginKey) -> Long? = { null }): HeldState {
        val (groups, plain) = split(local.backupManga)
        val owners = mutableMapOf<OriginKey, OriginKey>()
        val byKey = mutableMapOf<OriginKey, Known>()
        inLibrary(groups, fences, converted).forEach { held ->
            val title = held.title!!
            keysOf(title).forEach { byKey[it] = held }
            title.wrapper?.key?.let { owners[it] = title.owner }
        }
        fences.forEach { (owner, held) ->
            if (owner in byKey) return@forEach
            (held.title?.let(::keysOf).orEmpty() + owner + OriginKey(MERGED_SOURCE_ID, owner.url)).forEach { byKey.putIfAbsent(it, held) }
            held.title?.wrapper?.key?.let { owners.putIfAbsent(it, owner) }
        }
        return HeldState(byKey, owners, plain.associateBy { it.key() })
    }

    private fun inLibrary(groups: List<JsonObject>, fences: Map<OriginKey, Known>, converted: (OriginKey) -> Long?): List<Known> =
        read(groups, emptyMap()).first.map { (title, generation) ->
            Known(maxOf(generation, fences[title.owner]?.generation ?: 0L, converted(title.owner) ?: 0L), title)
        }

    // ---- what arrived --------------------------------------------------------------------------

    private class Taken(val titles: List<Arrived>, val loose: List<Origin>, val rest: List<JsonObject>)

    /**
     * Every merged title of an arrived body, judged against what is held. [since] is the last time this device's changes
     * went out, in seconds: a chapter not touched here after it takes a newer copy as it is, so that "mark as unread"
     * on the other side still counts.
     */
    private fun take(records: List<JsonObject>, known: HeldState, since: Long): Taken {
        val titles = mutableListOf<Arrived>()
        val loose = mutableListOf<Origin>()
        val present = records.mapTo(hashSetOf(), ::key)
        // Without its parent a manifest of the old form can't be followed (M5): then its records are an old app's.
        val named = records.mapNotNull { record -> carriedManifest(record)?.takeIf { it.title?.owner == key(record) } }
            .filter { it.native || keysOf(it.title!!).any { key -> key.source == MERGED_SOURCE_ID && key in present } }
            .flatMapTo(hashSetOf()) { keysOf(it.title!!) }

        // An old app says nothing of a title held in the new shape but its reading and its trackers (4.2).
        val old = records.filter { record -> key(record).let { it !in named && (known.byKey[it]?.generation ?: 0L) > 0L } }
        val foreign = mutableListOf<JsonObject>()
        old.groupBy { known.byKey.getValue(key(it)) }.forEach { (held, rows) ->
            if (held.title == null) {
                foreign += rows
                return@forEach
            }
            val (title, ownState) = admitted(rows, held.title, held.generation, since)
            titles += Arrived(title, held.generation, ownState = ownState)
        }
        // A merged title an old app made of listings this device holds in another one: its parent is kept for review.
        val told = old.mapTo(hashSetOf(), ::key)
        val others = records.filter { record ->
            key(record).source == MERGED_SOURCE_ID && key(record) !in named && key(record) !in told &&
                partsOf(record).any { part -> known.byKey[part]?.let { it.generation > 0L && it.title != null } == true }
        }
        others.forEach { parent ->
            told += key(parent)
            val held = known.byKey.getValue(partsOf(parent).first { part -> known.byKey[part]?.let { it.generation > 0L && it.title != null } == true })
            val at = titles.indexOfFirst { it.title.owner == held.title!!.owner }
            val title = if (at >= 0) titles[at].title else held.title!!
            // Its newest copy is enough, or every sync would add one.
            val marked = title.copy(trackers = raised(title.trackers, parent.items("tracking"), add = false))
                .let { it.copy(conflicts = it.conflicts.filterNot { old -> old.field == PEER_TITLE && old.from == key(parent) }) }
                .withConflicts(listOf(Conflict(PEER_TITLE, key(parent), lost = parent)))
            if (at >= 0) titles[at] = titles[at].copy(title = marked) else titles += Arrived(marked, held.generation, ownState = true)
        }

        val (arrived, rest) = read(records.filter { key(it) !in told }, known.owners)
        for (item in arrived) {
            val mine = keysOf(item.title).firstNotNullOfOrNull { known.byKey[it] }
            when {
                mine == null -> titles += item
                item.generation > mine.generation && mine.title == null -> titles += item
                // The title was taken apart here, and that is newer: only reading travels.
                mine.title == null -> loose += item.title.origins
                else -> fence(item, mine.title, mine.generation, since).let { (title, stray) ->
                    titles += title
                    loose += stray
                }
            }
        }
        loose += foreign.filter { key(it).source != MERGED_SOURCE_ID }
            .flatMap { convertMerges(tree(listOf(it))).titles }.flatMap { it.origins }
        return Taken(titles, loose, rest + foreign.filter { key(it).source == MERGED_SOURCE_ID && hasReading(it) })
    }

    private fun partsOf(parent: JsonObject) = parent.items("mergedMangaReferences").map { OriginKey(it.number("mangaSourceId"), it.text("mangaUrl")) }

    private fun hasReading(record: JsonObject) = record.items("chapters").isNotEmpty() || record.items("history").isNotEmpty()

    /**
     * [rows] of an old app read as the title held here (M5, M6): the manifest it lost, or never had, is put back, and what
     * the delta left out is this device's. The one reader then takes the reading and marks what else differs.
     */
    private fun admitted(rows: List<JsonObject>, held: GraphTitle, generation: Long, since: Long): Pair<GraphTitle, Boolean> {
        val mine = oldRecords(withoutReading(held), generation)
        val carrier = mine.first { key(it) == held.owner }
        val sent = rows.associateBy(::key).toMutableMap()
        // Another record of the same address is folded by the reader (K5).
        val twice = rows.filter { sent[key(it)] !== it }
        sent[held.owner] = withManifestOf(sent[held.owner] ?: carrier, carrier)
        mine.filter { key(it).source == MERGED_SOURCE_ID }.forEach { sent.putIfAbsent(key(it), it) }
        val read = convertMerges(tree(sent.values + twice)).titles.firstOrNull { it.owner == held.owner }
            // Not to be read as that title: nothing of it may be lost, so every origin's reading is taken alone.
            ?: held.copy(
                origins = held.origins.map { origin ->
                    val alone = rows.firstOrNull { key(it) == origin.key }?.let { convertMerges(tree(listOf(it))).titles.firstOrNull()?.origins?.first() }
                    origin.copy(releases = alone?.releases.orEmpty(), orphanHistory = alone?.orphanHistory.orEmpty())
                },
            )
        val keepLocal = newer(held, read)
        val base = joined(topology = held, state = if (keepLocal) held else read, first = held, second = read, since = since)
        val result = if (keepLocal) {
            base.copy(
                conflicts = (base.conflicts + read.conflicts).distinct(),
                review = (base.review + read.review).distinct(),
            )
        } else {
            base
        }
        return result to (keepLocal || rows.none { key(it).source == MERGED_SOURCE_ID })
    }

    // ---- the fence (section 4.1) ---------------------------------------------------------------

    private fun fence(item: Arrived, kept: GraphTitle, generation: Long, since: Long): Pair<Arrived, List<Origin>> {
        val title = item.title
        val same = topology(title) == topology(kept)
        // Its partner already decided the same tie and named what lost here.
        val decided = title.conflicts.any { it.field == PEER_TITLE && topologyOf(it.lost) == topology(kept) }
        val theirs = when {
            item.generation != generation -> item.generation > generation
            else -> same || decided || topology(title) > topology(kept)
        }
        val (winner, loser) = if (theirs) title to kept else kept to title
        val older = item.generation < generation
        // An older title says nothing but its reading; of two states the one changed last counts.
        val state = if (older || newer(kept, title)) kept else title
        var result = joined(winner, state, first = kept, second = title, since = since, addTrackers = !older)
        result = result.withConflicts(if (older) emptyList() else kept.conflicts + title.conflicts)
        if (item.generation == generation && !same && !decided) {
            result = result.withConflicts(listOf(Conflict(PEER_TITLE, winner.owner, lost = GraphJson.encodeToJsonElement(GraphTitle.serializer(), withoutReading(loser)))))
        }
        val placed = result.origins.mapTo(hashSetOf()) { it.key }
        val stray = title.origins.filter { it.key !in placed }
        // An old app names no generation, so its title always looks older. The categories it chose since still count (M5),
        // nothing else of its state does (M6).
        val categories = title.state["categories"]
        if (older && item.generation == 0L && categories != null && newer(title, kept)) {
            return Arrived(result.copy(state = JsonObject(result.state + ("categories" to categories))), generation) to stray
        }
        return Arrived(result, maxOf(item.generation, generation), ownState = state === kept) to stray
    }

    /**
     * What a generation is about: the owner, the parent, and the origins with their roles. Reading, state, priorities and
     * a record that has not arrived yet are no edit of it. One spelling, so that two devices compare the same text.
     */
    fun topology(title: GraphTitle): String = JsonObject(
        mapOf(
            "origins" to JsonArray(
                title.origins.sortedBy { it.key }.map { origin ->
                    JsonObject(
                        mapOf(
                            "role" to JsonPrimitive((if (origin.role == Role.pending) Role.attached else origin.role).name),
                            "source" to JsonPrimitive(origin.key.source),
                            "url" to JsonPrimitive(origin.key.url),
                        ),
                    )
                },
            ),
            "owner" to JsonPrimitive(keyText(title.owner)),
            "wrapper" to JsonPrimitive(title.wrapper?.key?.let(::keyText).orEmpty()),
        ),
    ).toString()

    private fun topologyOf(lost: JsonElement): String? =
        runCatching { topology(GraphJson.decodeFromJsonElement(GraphTitle.serializer(), lost)) }.getOrNull()

    /**
     * Whether the state of [first] was changed later than that of [second]: by the counter, then by the time. An old app
     * counts a change on the merged entry alone and the new ones on the owner, so the higher of the two is the title's.
     */
    private fun newer(first: GraphTitle, second: GraphTitle): Boolean {
        fun records(title: GraphTitle) = listOfNotNull(title.origins.firstOrNull { it.key == title.owner }?.header, title.wrapper?.header)
        val (mine, theirs) = records(first) to records(second)
        if (mine.isEmpty() || theirs.isEmpty()) return false
        fun highest(of: List<JsonObject>, name: String) = of.maxOf { it.number(name) }
        return compareValuesBy(mine, theirs, { highest(it, "version") }, { highest(it, "lastModifiedAt") }) > 0
    }

    // ---- two copies of one title ---------------------------------------------------------------

    /** The origins and roles of [topology], the state of [state], and the reading and trackers of both, never less of any. */
    private fun joined(
        topology: GraphTitle,
        state: GraphTitle,
        first: GraphTitle,
        second: GraphTitle,
        since: Long,
        addTrackers: Boolean = true,
    ): GraphTitle {
        val origins = topology.origins.map { origin ->
            val mine = first.origins.firstOrNull { it.key == origin.key }
            val theirs = second.origins.firstOrNull { it.key == origin.key }
            val settings = state.origins.firstOrNull { it.key == origin.key } ?: origin
            val header = listOfNotNull(theirs?.header, mine?.header).let { both -> both.maxByOrNull { it.number("version") } }
            origin.copy(
                role = if (origin.role == Role.pending && header != null) Role.attached else origin.role,
                update = settings.update,
                download = settings.download,
                priority = settings.priority,
                edgeExtra = settings.edgeExtra,
                header = header,
                releases = releases(mine?.releases.orEmpty(), theirs?.releases.orEmpty(), since),
                orphanHistory = (mine?.orphanHistory.orEmpty() + theirs?.orphanHistory.orEmpty()).groupBy { it.text("url") }
                    .map { (_, rows) -> rows.reduce(::longer) }.sortedWith { a, b -> compareUrls(a.text("url"), b.text("url")) },
            )
        }
        val other = if (state === first) second else first
        return topology.copy(
            state = state.state,
            infoOrigin = state.infoOrigin.takeIf { info -> origins.any { it.key == info } } ?: topology.infoOrigin,
            sortMode = state.sortMode,
            origins = origins,
            trackers = raised(state.trackers, other.trackers, addTrackers),
            trackerRecords = topology.trackerRecords + (first.trackerRecords + second.trackerRecords).filter { record ->
                topology.trackerRecords.none { it.from == record.from && it.record.number("syncId") == record.record.number("syncId") }
            }.distinctBy { it.from to it.record.number("syncId") },
            wrapper = topology.wrapper?.let { it.copy(header = (state.wrapper ?: it).header) },
            recovery = recovery(first.recovery, second.recovery),
            conflicts = state.conflicts,
            review = state.review,
        )
    }

    /** A tracker of the same entry only moves forward. One [others] alone has is added with [add]: losing a link is worse. */
    private fun raised(trackers: List<JsonObject>, others: List<JsonObject>, add: Boolean): List<JsonObject> = trackers.map { row ->
        val same = others.filter { it.number("syncId") == row.number("syncId") && sameEntry(it, row) }
        if (same.isEmpty()) return@map row
        TRACKING.canonical(
            row.with(
                "lastChapterRead" to JsonPrimitive((same + row).maxOf { it.real("lastChapterRead") }),
                "totalChapters" to JsonPrimitive((same + row).maxOf { it.number("totalChapters") }),
            ),
        )
    } + if (add) others.filter { row -> trackers.none { it.number("syncId") == row.number("syncId") } } else emptyList()

    private fun sameEntry(first: JsonObject, second: JsonObject): Boolean {
        fun id(row: JsonObject) = row.number("mediaId").takeIf { it != 0L } ?: row.number("mediaIdInt")
        return if (id(first) != 0L && id(second) != 0L) {
            id(first) == id(second)
        } else {
            first.text("trackingUrl").isNotEmpty() && first.text("trackingUrl") == second.text("trackingUrl")
        }
    }

    private fun recovery(first: List<Recovery>, second: List<Recovery>): List<Recovery> =
        (first + second).groupBy { it.url }.map { (url, rows) ->
            Recovery(
                url,
                rows.flatMap { it.chapters }.distinct(),
                rows.flatMap { it.history }.distinct(),
                rows.flatMap { it.candidates }.distinct(),
            )
        }.sortedWith { a, b -> compareUrls(a.url, b.url) }

    private fun releases(mine: List<Release>, theirs: List<Release>, since: Long): List<Release> {
        val result = mine.associateBy { it.chapter.text("url") }.toMutableMap()
        theirs.forEach { release -> result.merge(release.chapter.text("url"), release) { held, arrived -> joined(held, arrived, since) } }
        return result.values.sortedWith { a, b -> compareUrls(a.chapter.text("url"), b.chapter.text("url")) }
    }

    /** The further place, the later time, the longer duration, the bookmark of either. */
    private fun joined(mine: Release, theirs: Release, since: Long): Release {
        val untouched = mine.chapter.number("lastModifiedAt") < since && theirs.chapter.number("version") > mine.chapter.number("version")
        val further = listOf(theirs.chapter, mine.chapter).maxWith(compareBy({ it.flag("read") }, { it.number("lastPageRead") }))
        val chapter = if (untouched) {
            theirs.chapter
        } else {
            CHAPTER.canonical(
                theirs.chapter.with(
                    "read" to JsonPrimitive(further.flag("read")),
                    "lastPageRead" to JsonPrimitive(further.number("lastPageRead")),
                    "bookmark" to JsonPrimitive(mine.chapter.flag("bookmark") || theirs.chapter.flag("bookmark")),
                    "lastModifiedAt" to JsonPrimitive(maxOf(mine.chapter.number("lastModifiedAt"), theirs.chapter.number("lastModifiedAt"))),
                    "version" to JsonPrimitive(maxOf(mine.chapter.number("version"), theirs.chapter.number("version"))),
                ),
            )
        }
        return Release(
            chapter = chapter,
            history = listOfNotNull(mine.history, theirs.history).reduceOrNull(::longer),
            chapterVariants = (theirs.chapterVariants + mine.chapterVariants).distinct(),
            historyVariants = (theirs.historyVariants + mine.historyVariants).distinct(),
        )
    }

    private fun longer(first: JsonObject, second: JsonObject): JsonObject = HISTORY.canonical(
        first.with(
            "lastRead" to JsonPrimitive(maxOf(first.number("lastRead"), second.number("lastRead"))),
            "readDuration" to JsonPrimitive(maxOf(first.number("readDuration"), second.number("readDuration"))),
        ),
    )

    private fun GraphTitle.withConflicts(more: List<Conflict>): GraphTitle {
        val all = (conflicts + more).distinct()
        val peer = more.any { it.field == PEER_TITLE && it !in conflicts } && "peer" !in review
        return copy(conflicts = all, review = if (peer) review + "peer" else review)
    }

    /**
     * A listing whose reading travels without its title. One that is in this library as a title of its own keeps that
     * title's state; any other is not a favourite and has no manifest, so it is no member.
     */
    private fun looseRecord(origin: Origin, plain: Map<OriginKey, BackupManga>): JsonObject? {
        if (origin.releases.isEmpty() && origin.orphanHistory.isEmpty()) return null
        val own = plain[origin.key]?.let { record(it.copy(chapters = emptyList(), history = emptyList())) }
        val header = own ?: JsonObject((origin.header ?: address(origin.key)) - listOf("memo", "categories", "tracking").toSet())
            .with("favorite" to JsonPrimitive(false))
        return MANGA.canonical(
            header.with(
                "chapters" to JsonArray(origin.releases.map { it.chapter }),
                "history" to JsonArray(origin.releases.mapNotNull { it.history } + origin.orphanHistory),
            ),
        )
    }

    private fun address(key: OriginKey) = JsonObject(mapOf("source" to JsonPrimitive(key.source), "url" to JsonPrimitive(key.url)))

    // ---- the entrances -------------------------------------------------------------------------

    /**
     * What goes up to a partner that knows the contract: each merged title of which anything is in [riding], in the native
     * form. [merged] holds every record of this device's merged titles, the source of a whole manifest.
     */
    fun outgoing(merged: Backup, riding: Backup, fences: Map<OriginKey, Known>, converted: (OriginKey) -> Long? = { null }): Backup {
        val titles = inLibrary(split(merged.backupManga).first, fences, converted)
        if (titles.isEmpty()) return riding
        val placed = titles.flatMapTo(hashSetOf()) { keysOf(it.title!!) }
        val (rides, rest) = riding.backupManga.partition { it.key() in placed }
        val sent = rides.groupBy { it.key() }
        val records = titles.flatMap { (generation, title) ->
            if (keysOf(title!!).none { it in sent }) return@flatMap emptyList()
            val changed = title.origins.map { origin ->
                val rows = sent[origin.key].orEmpty()
                val chapters = rows.flatMapTo(hashSetOf()) { row -> row.chapters.map { it.url } }
                val history = rows.flatMapTo(hashSetOf()) { row -> row.history.map { it.url } }
                origin.copy(
                    // The manifest holds a release with variants whole, whether its row changed or not (M2).
                    releases = origin.releases.filter { release ->
                        release.chapter.text("url") in chapters || release.chapterVariants.isNotEmpty() || release.historyVariants.isNotEmpty()
                    },
                    orphanHistory = origin.releases.filter { it.chapter.text("url").let { url -> url in history && url !in chapters } }
                        .filter { it.chapterVariants.isEmpty() && it.historyVariants.isEmpty() }.mapNotNull { it.history } +
                        origin.orphanHistory.filter { it.text("url") in history },
                )
            }
            nativeRecords(title.copy(origins = changed), generation, sent.keys)
        }
        return riding.copy(backupManga = rest + records.map(::manga))
    }

    /** What goes to the store from an arrived answer: every merged title judged and in the native form, the rest as it is. */
    fun stage(incoming: Backup, known: HeldState, since: Long = 0L): Staged {
        val (groups, plain) = split(incoming.backupManga, known.byKey.keys)
        if (groups.isEmpty()) return Staged(incoming, emptyList())
        val taken = take(groups, known, since)
        // Category numbers mean something only beside the list they came with. Without them the store leaves its own.
        val titles = taken.titles.map { if (it.ownState) it.copy(title = it.title.copy(state = JsonObject(it.title.state - "categories"))) else it }
        val records = taken.rest + titles.flatMap { nativeRecords(it.title, it.generation) } +
            taken.loose.mapNotNull { looseRecord(it, known.plain) }
        return Staged(incoming.copy(backupManga = plain + records.map(::manga)), taken.titles)
    }

    /** What the merge of a file left, for the store: the titles both sides agreed on, in the native form. */
    fun native(merged: Backup): Staged {
        val (groups, plain) = split(merged.backupManga)
        if (groups.isEmpty()) return Staged(merged, emptyList())
        val (titles, rest) = read(groups, emptyMap())
        val records = rest + titles.flatMap { nativeRecords(it.title, it.generation) }
        return Staged(merged.copy(backupManga = plain + records.map(::manga)), titles)
    }

    /** The old form for a file, which the present app reads, with the generation of every title this device knows one of. */
    fun legacy(local: Backup, known: HeldState): Backup {
        val (groups, plain) = split(local.backupManga)
        val (titles, rest) = read(groups, known.owners)
        val old = titles.map { item -> item to maxOf(item.generation, known.byKey[item.title.owner]?.generation ?: 0L) }
        if (old.none { it.second > 0L }) return local
        val (stamped, asItIs) = old.partition { it.second > 0L }
        val untouched = asItIs.flatMapTo(hashSetOf()) { keysOf(it.first.title) }
        return local.copy(
            backupManga = plain + (rest + groups.filter { key(it) in untouched }).map(::manga) +
                stamped.flatMap { (item, generation) -> oldRecords(item.title, generation) }.map(::manga),
        )
    }

    /**
     * Both sides of a file sync before the ordinary merge, which goes record by record: it could take the parent of one side
     * and the manifest of the other. So every title in the new shape is decided here once, and both sides get that same
     * title, each with its own chapters. Titles in the old shape on both sides are left to the ordinary merge.
     */
    fun align(local: Backup, remote: Backup, known: HeldState): Aligned {
        val (theirs, theirPlain) = split(remote.backupManga, known.byKey.keys)
        val (mine, _) = split(local.backupManga)
        val fromFile = read(theirs, known.owners).first
        val newShape = fromFile.filter { item ->
            item.generation > 0L || theirs.any { key(it) == item.title.owner && carriedManifest(it) != null }
        }.flatMapTo(hashSetOf()) { keysOf(it.title) } + known.byKey.filterValues { it.generation > 0L }.keys
        val (judged, old) = theirs.partition { key(it) in newShape || partsOf(it).any(newShape::contains) }
        if (judged.isEmpty()) return Aligned(legacy(local, known), remote)

        // Two numberings of categories meet; the titles are read with this device's, which learns the ones it lacks.
        val used = judged.flatMapTo(hashSetOf()) { row -> row["categories"]?.jsonArray.orEmpty().map { it.jsonPrimitive.long } }
        var next = (local.backupCategories + remote.backupCategories).maxOfOrNull { it.order } ?: 0L
        val learned = remote.backupCategories.filter { it.order in used && local.backupCategories.none { own -> own.name == it.name } }
            .map { ProtoBuf.decodeFromByteArray(BackupCategory.serializer(), ProtoBuf.encodeToByteArray(BackupCategory.serializer(), it)).apply { order = ++next } }
        val categories = local.backupCategories + learned
        val orders = remote.backupCategories.associate { category -> category.order to categories.firstOrNull { it.name == category.name }?.order }
        val taken = take(judged.map { it.withOrders(orders) }, known, since = 0L)
        val localTitles = read(mine, known.owners).first
        fun heldAs(title: GraphTitle) = localTitles.firstOrNull { local -> keysOf(local.title).any { it in keysOf(title) } }?.title
        val decided = taken.titles.flatMapTo(hashSetOf()) { item ->
            // The parent of the side that lost goes too: its reading, trackers and state are in the title now.
            keysOf(item.title) + heldAs(item.title)?.let(::keysOf).orEmpty().filter { it.source == MERGED_SOURCE_ID }
        }
        val here = mutableListOf<BackupManga>()
        val there = mutableListOf<BackupManga>()
        val arrived = judged.groupBy(::key)
        taken.titles.forEach { item ->
            val held = heldAs(item.title)
            oldRecords(item.title, item.generation).map(::manga).forEach { row ->
                // Reading without a source (P8) is one list for both sides.
                here += if (row.source == MERGED_SOURCE_ID) row else row.copy(chapters = held?.origins?.firstOrNull { it.key == row.key() }?.releases.orEmpty().map { chapter(row, it) })
                // The lower counter: of this copy only the chapters count.
                val sent = arrived[row.key()].orEmpty().flatMap { manga(it).chapters }
                there += row.copy(version = -1L, lastModifiedAt = -1L, chapters = sent)
            }
        }
        val loose = taken.loose.mapNotNull { looseRecord(it, known.plain) }.map(::manga)
        val looseKeys = loose.mapTo(hashSetOf()) { it.key() }
        val restLocal = legacy(local.copy(backupManga = local.backupManga.filter { it.key() !in decided }), known).backupManga
        return Aligned(
            local.copy(backupManga = restLocal + here, backupCategories = categories),
            remote.copy(
                backupManga = theirPlain + (old + taken.rest.filter { key(it) !in looseKeys }).map(::manga) + there +
                    // Only its chapters count where this library has the listing itself.
                    loose.map { if (it.key() in known.plain) it.copy(version = -1L, lastModifiedAt = -1L) else it },
            ),
        )
    }

    private fun chapter(row: BackupManga, release: Release) =
        manga(MANGA.canonical(address(row.key()).with("chapters" to JsonArray(listOf(release.chapter))))).chapters.single()

    private fun JsonObject.withOrders(orders: Map<Long, Long?>): JsonObject {
        val own = this["categories"] ?: return this
        return with("categories" to JsonArray(own.jsonArray.mapNotNull { orders[it.jsonPrimitive.long] }.map { JsonPrimitive(it) }))
    }

    // ---- small helpers -------------------------------------------------------------------------

    private fun JsonObject.with(vararg values: Pair<String, JsonElement?>): JsonObject =
        JsonObject(this - values.map { it.first }.toSet() + values.mapNotNull { (name, value) -> value?.let { name to it } })

    private fun JsonObject.number(name: String): Long = this[name]?.jsonPrimitive?.long ?: 0L
    private fun JsonObject.real(name: String): Float = this[name]?.jsonPrimitive?.content?.toFloat() ?: 0f
    private fun JsonObject.text(name: String): String = this[name]?.jsonPrimitive?.content.orEmpty()
    private fun JsonObject.flag(name: String): Boolean = this[name]?.jsonPrimitive?.boolean ?: false
    private fun JsonObject.items(name: String): List<JsonObject> = this[name]?.jsonArray?.map { it.jsonObject }.orEmpty()
}
