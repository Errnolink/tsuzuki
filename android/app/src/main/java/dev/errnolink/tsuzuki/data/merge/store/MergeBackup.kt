package dev.errnolink.tsuzuki.data.merge.store

import dev.errnolink.tsuzuki.data.backup.RestoredChapterMerge
import dev.errnolink.tsuzuki.data.merge.edit.AttachResult
import dev.errnolink.tsuzuki.data.merge.edit.ChangeMainSourceResult
import dev.errnolink.tsuzuki.data.merge.edit.DetachResult
import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.edit.OriginSettingUpdate
import dev.errnolink.tsuzuki.data.merge.edit.UpdateSettingsResult
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.data.merge.graph.nativeRecords
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.MergeGraph
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage
import dev.errnolink.tsuzuki.data.merge.graph.Release
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.convertMerges
import dev.errnolink.tsuzuki.data.merge.graph.projectMerges
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.protobuf.ProtoBuf
import tachiyomi.data.ChapterByOrigin
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date

/**
 * A converted title in a backup file: out as the old shape an older app reads (contract section 9), and in again as
 * the title it is. The backup creator and the restorer call this only while [MergeStoreSwitch.ENABLED] is true.
 */
class MergeBackup private constructor(
    private val handler: DatabaseHandler,
    private val storeProvider: () -> MergeStore,
    private val categoriesProvider: () -> GetCategories,
    private val folders: FolderTokens,
) {
    private val store: MergeStore by lazy(storeProvider)
    private val getCategories: GetCategories by lazy(categoriesProvider)

    /** What a sync decided is not asked about again, and its number comes with it. */
    private val edit by lazy { MergeEdit(handler, store.creator, folders, editGate = { null }, fences = null) }

    constructor(
        handler: DatabaseHandler = Injekt.get(),
        store: MergeStore = MergeStore(),
        getCategories: GetCategories = Injekt.get(),
        folders: FolderTokens = MergeFolders.tokens,
    ) : this(handler, { store }, { getCategories }, folders)

    /** [mangas] and [records] in the same order, one record per manga. A converted title leaves as its projection. */
    suspend fun project(
        mangas: List<Manga>,
        records: List<BackupManga>,
        options: BackupOptions = BackupOptions(),
    ): List<BackupManga> {
        val converted = store.convertedOwnerIds().toHashSet()
        if (mangas.none { it.id in converted }) return records
        require(mangas.size == records.size) { "one record for every manga" }
        val titles = ArrayList<GraphTitle>()
        val plain = ArrayList<BackupManga>(records.size)
        val unconvertedParents = ArrayList<JsonObject>()
        val generations = HashMap<OriginKey, Long>()
        // One transaction for all of them: 93 titles read one by one hold up every sync.
        val stored = handler.await(inTransaction = true) {
            mangas.filter { it.id in converted }.associate { manga ->
                val title = store.title(manga.id)
                if (title != null) generations[title.owner] = merge_storeQueries.journal(manga.id).executeAsOne().generation
                manga.id to title
            }
        }
        for ((manga, record) in mangas.zip(records)) {
            val title = stored[manga.id]
            if (title == null) {
                plain += record
                if (manga.source == MERGED_SOURCE_ID) unconvertedParents += recordJson(record)
                continue
            }
            titles += applyOptions(title, options)
        }
        if (titles.isEmpty()) return records
        val takenParents = unconvertedParents.map { it.key() }.toHashSet()
        val seenWrappers = HashSet<OriginKey>()
        val (safe, clashing) = titles.partition { title ->
            title.wrapper?.key.let { it == null || (it !in takenParents && seenWrappers.add(it)) }
        }
        val projection = projectMerges(MergeGraph(titles = safe, retired = unconvertedParents))
        // P7: a title whose old parent would share its address with another one has no old shape. It leaves in its own,
        // without a parent: this app reads it back whole, an older one sees its listings. It never stops the backup.
        val native = (clashing + projection.blocked).flatMap { nativeRecords(it, generations[it.owner] ?: 1L) }.map(::recordOf)
        val projected = projection.backup.items("backupManga")
            .dropLast(unconvertedParents.size)
            .map(::recordOf)
        return plain + projected + native
    }

    private fun applyOptions(title: GraphTitle, options: BackupOptions): GraphTitle {
        var state = title.state
        if (!options.categories) state = state.without(listOf("categories"))
        if (!options.customInfo) state = state.without(CUSTOM_FIELDS)
        val origins = title.origins.map { origin ->
            origin.copy(
                releases = if (!options.chapters) {
                    emptyList()
                } else if (!options.history) {
                    origin.releases.map { it.copy(history = null, historyVariants = emptyList()) }
                } else {
                    origin.releases
                },
                orphanHistory = if (options.history) origin.orphanHistory else emptyList(),
            )
        }
        val recovery = title.recovery.mapNotNull { rec ->
            val chapters = if (options.chapters) rec.chapters else emptyList()
            val history = if (options.history) rec.history else emptyList()
            if (chapters.isEmpty() && history.isEmpty()) null else rec.copy(chapters = chapters, history = history)
        }
        return title.copy(
            state = state,
            trackers = if (options.tracking) title.trackers else emptyList(),
            origins = origins,
            recovery = recovery,
        )
    }

    /**
     * The records of a file, after the Neko mapper. A title of several listings, or one with a merged title of its
     * own, is written as the title it is. What comes back goes to the ordinary restore: plain titles, a title that
     * waits for the reader's answer, groups kept whole (G6), and a group this database still holds in the old shape,
     * because converting what is here asks for a backup first.
     */
    suspend fun restore(
        records: List<BackupManga>,
        categories: List<BackupCategory>,
        isSync: Boolean = false,
        onError: (title: String, error: Exception) -> Unit = { _, e -> throw e },
    ): List<BackupManga> {
        if (records.isEmpty()) return emptyList()
        val hasMergeRecord = records.any { record ->
            record.source == MERGED_SOURCE_ID ||
                record.mergedMangaReferences.isNotEmpty() ||
                record.memo.mayCarryManifest()
        }
        val hasConverted = handler.await(inTransaction = false) {
            merge_storeQueries.convertedOwnerIds().executeAsList().isNotEmpty()
        }
        if (!hasMergeRecord && !hasConverted) return records
        val owners = handler.awaitList {
            merge_storeQueries.ownerAliases(MERGED_SOURCE_ID) { parentUrl, ownerSource, ownerUrl ->
                OriginKey(MERGED_SOURCE_ID, parentUrl) to OriginKey(ownerSource, ownerUrl)
            }
        }.toMap()
        val graph = convertMerges(JsonObject(mapOf("backupManga" to records.map(::recordJson).array())), owners)
        // A question that waits for the reader keeps a title from being converted, not an answered sync from being stored.
        val hereAlready = if (!isSync) {
            emptySet()
        } else {
            handler.await(inTransaction = false) {
                graph.titles.filter { it.review.isNotEmpty() && findConvertedOwner(liveKeysOf(it)) != null }.mapTo(HashSet()) { it.owner }
            }
        }
        val (kept, plain) = graph.titles.partition { title ->
            (title.wrapper != null || title.origins.size > 1) && (title.review.isEmpty() || title.owner in hereAlready)
        }
        val generations = records.filter { it.memo.mayCarryManifest() }.mapNotNull { record ->
            carriedManifest(recordJson(record.copy(chapters = emptyList(), history = emptyList())))
                ?.let { carried -> carried.title?.owner?.let { it to carried.generation } }
        }.toMap()
        val dbCategories = if (kept.isEmpty()) emptyList() else getCategories.await()
        val leftToOrdinary = kept.flatMap { title ->
            try {
                val (writtenOwner, left) = handler.await(inTransaction = true) { write(title, categories, dbCategories, isSync, generations[title.owner]) }
                if (writtenOwner != null) {
                    val hasOutbox = handler.awaitList {
                        merge_storeQueries.outboxOf(writtenOwner) { id, _, _ -> id }
                    }.isNotEmpty()
                    if (hasOutbox) store.finishWork(writtenOwner)
                }
                left
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One title that can not be written is named; the others are still restored.
                onError(title.state.text("title").orEmpty(), e)
                emptyList()
            }
        }
        val remainingPlain = ArrayList<GraphTitle>(plain.size)
        for (title in plain) {
            val keys = liveKeysOf(title)
            val convertedOwner = handler.await(inTransaction = false) { findConvertedOwner(keys) }
            if (convertedOwner != null) {
                handler.await(inTransaction = true) { mergeTitleReleasesIntoConverted(convertedOwner, title, isSync) }
            } else {
                remainingPlain += title
            }
        }
        val remainingQuarantine = ArrayList(graph.quarantine.filter { q ->
            val convertedOwner = handler.await(inTransaction = false) { findConvertedOwner(q.records.map { it.key() }) }
            if (convertedOwner != null) {
                handler.await(inTransaction = true) { mergeRecordReleasesIntoConverted(convertedOwner, q.records, isSync) }
                false
            } else {
                true
            }
        })
        val projected = projectMerges(graph.copy(titles = remainingPlain, quarantine = remainingQuarantine))
        check(projected.blocked.isEmpty()) { "a title in the file has no old shape an older app can read" }
        return leftToOrdinary + projected.backup.items("backupManga").map(::recordOf)
    }

    private fun liveKeysOf(title: GraphTitle): List<OriginKey> =
        (listOf(title.owner) + title.origins.filter { it.role != Role.detached }.map { it.key } + listOfNotNull(title.wrapper?.key)).distinct()

    private fun Database.findConvertedOwner(keys: Collection<OriginKey>): Long? {
        val q = merge_storeQueries
        for (key in keys) {
            if (key.source != MERGED_SOURCE_ID) {
                val originOwner = q.liveOriginByKey(key.source, key.url).executeAsOneOrNull()?.manga_id
                if (originOwner != null && q.journal(originOwner).executeAsOneOrNull() != null) return originOwner
            }
            val aliasOwner = q.alias(key.source, key.url).executeAsOneOrNull()
                ?.takeIf { it.state == MergeStore.ATTACHED }
                ?.manga_id
            if (aliasOwner != null && q.journal(aliasOwner).executeAsOneOrNull() != null) return aliasOwner
        }
        return null
    }

    private fun Database.mergeTitleReleasesIntoConverted(owner: Long, title: GraphTitle, isSync: Boolean) {
        val q = merge_storeQueries
        q.setMangaSyncing(isSyncing = 1L, mangaId = owner)
        title.origins.forEach { origin ->
            val existing = q.originByKey(owner, origin.key.source, origin.key.url).executeAsOneOrNull() ?: return@forEach
            origin.releases.forEach { release -> writeRelease(owner, existing._id, release, isSync) }
        }
        q.setMangaSyncing(isSyncing = 0L, mangaId = owner)
        q.setChaptersSyncing(isSyncing = 0L, mangaId = owner)
    }

    private fun Database.mergeRecordReleasesIntoConverted(owner: Long, records: List<JsonObject>, isSync: Boolean) {
        val q = merge_storeQueries
        q.setMangaSyncing(isSyncing = 1L, mangaId = owner)
        records.forEach { rec ->
            val key = rec.key()
            if (key.source == MERGED_SOURCE_ID) return@forEach
            val existing = q.originByKey(owner, key.source, key.url).executeAsOneOrNull() ?: return@forEach
            val historyByUrl = rec.items("history").groupBy { it.text("url").orEmpty() }
            rec.items("chapters").forEach { chapter ->
                val url = chapter.text("url").orEmpty()
                val sessions = historyByUrl[url].orEmpty()
                val history = sessions.maxByOrNull { it.number("lastRead") }?.let { latest ->
                    val maxDuration = sessions.maxOf { it.number("readDuration") }
                    JsonObject(latest + ("readDuration" to JsonPrimitive(maxDuration)))
                }
                writeRelease(owner, existing._id, Release(chapter, history), isSync)
            }
        }
        q.setMangaSyncing(isSyncing = 0L, mangaId = owner)
        q.setChaptersSyncing(isSyncing = 0L, mangaId = owner)
    }

    /** Writes one title as it is. Its old records come back when this database holds them still. */
    private suspend fun Database.write(
        title: GraphTitle,
        categories: List<BackupCategory>,
        dbCategories: List<Category>,
        isSync: Boolean,
        generation: Long?,
    ): Pair<Long?, List<BackupManga>> {
        val q = merge_storeQueries
        val liveKeys = liveKeysOf(title)
        val convertedOwner = findConvertedOwner(liveKeys)
        val primary = title.origins.first { it.role == Role.primary }
        val header = primary.header ?: JsonObject(
            mapOf("source" to JsonPrimitive(title.owner.source), "url" to JsonPrimitive(title.owner.url)),
        )
        val shown = shownAs(title, header)
        val rowsHere = if (convertedOwner != null) {
            emptyList()
        } else {
            liveKeys.mapNotNull { key -> q.mangaIdByKey(key.source, key.url).executeAsOneOrNull()?.let { key to it } }
        }
        // Listings opened or kept here one by one become this title. One the reader still has merged in the old shape
        // stays that way until he updates it, because that asks for a backup first.
        val joins = rowsHere.isNotEmpty() && title.origins.any { it.key != title.owner && it.role.isLive() } &&
            rowsHere.none { (key, id) ->
                key.source == MERGED_SOURCE_ID || merge_editQueries.activeLegacyParent(id).executeAsOneOrNull() != null
            }
        if (rowsHere.isNotEmpty() && !joins) {
            return null to projectMerges(MergeGraph(titles = listOf(title))).backup.items("backupManga").map(::recordOf)
        }
        val owner = convertedOwner ?: rowsHere.firstOrNull { it.first == title.owner }?.second ?: insertRow(shown)
        val fresh = convertedOwner == null && !joins
        if (!fresh) {
            val before = q.mangaRow(owner, ::rawManga).executeAsOne().values
            // The sync has decided whose sources count (EXCHANGE.md 4.1); an edit made here since then is newer still.
            val whole = joins || (isSync && generation != null && generation >= q.journal(owner).executeAsOne().generation)
            takeSources(owner, title, whole, generation)
            q.setMangaSyncing(isSyncing = 1L, mangaId = owner)
            writeState(owner, before, shown, title, categories, dbCategories, isSync)
        }
        val originIds = HashMap<OriginKey, Long>()
        val addedOrigins = ArrayList<dev.errnolink.tsuzuki.data.merge.graph.Origin>()
        for (origin in title.origins) {
            val existingOriginId = q.originByKey(owner, origin.key.source, origin.key.url).executeAsOneOrNull()?._id
            originIds[origin.key] = existingOriginId ?: run {
                val roleToInsert = if (!fresh && origin.role == Role.primary) Role.attached else origin.role
                val (sourceDir, titleDir) = origin.header?.text("title")?.let { folders.of(origin.key.source, it) } ?: (null to null)
                q.insertOrigin(
                    owner, origin.key.source, origin.key.url, roleToInsert.name.lowercase(), origin.header?.text("title"), null,
                    sourceDir, titleDir, origin.priority, if (origin.update) 1L else 0L, if (origin.download) 1L else 0L, null,
                )
                val newId = q.lastRowId().executeAsOne()
                if (!fresh) {
                    val aliasState = if (roleToInsert == Role.detached) "detached" else MergeStore.ATTACHED
                    val existingAlias = q.alias(origin.key.source, origin.key.url).executeAsOneOrNull()
                    val takenByOther = existingAlias != null && existingAlias.manga_id != owner &&
                        existingAlias.state == MergeStore.ATTACHED && q.journal(existingAlias.manga_id).executeAsOneOrNull() != null
                    if (!takenByOther) {
                        q.upsertAlias(origin.key.source, origin.key.url, owner, newId, null, aliasState, 1L)
                    }
                    addedOrigins += origin.copy(role = roleToInsert)
                }
                newId
            }
        }
        if (fresh) {
            title.state.texts("excludedScanlators").forEach { q.insertExcludedScanlator(owner, it) }
            categoryOrders(title).forEach { order ->
                val name = categories.firstOrNull { it.order == order }?.name ?: return@forEach
                dbCategories.firstOrNull { it.name == name }?.let { q.insertCategoryLink(owner, it.id) }
            }
            title.recovery.forEach {
                q.upsertRecovery(owner, it.url, it.chapters.array().toString(), it.history.array().toString())
            }
            title.conflicts.forEach {
                q.insertConflict(owner, originIds[it.from], it.field, it.kept?.toString(), it.lost.toString())
            }
            title.origins.forEach { origin ->
                val aliasState = if (origin.role == Role.detached) "detached" else MergeStore.ATTACHED
                val existingAlias = q.alias(origin.key.source, origin.key.url).executeAsOneOrNull()
                val takenByOther = existingAlias != null && existingAlias.manga_id != owner &&
                    existingAlias.state == MergeStore.ATTACHED && q.journal(existingAlias.manga_id).executeAsOneOrNull() != null
                if (!takenByOther) {
                    q.upsertAlias(origin.key.source, origin.key.url, owner, originIds.getValue(origin.key), null, aliasState, 1L)
                }
            }
            title.wrapper?.let { q.upsertAlias(MERGED_SOURCE_ID, it.key.url, owner, null, null, MergeStore.ATTACHED, 1L) }
            val customFields = title.state.only(CUSTOM_FIELDS)
            if (customFields.isNotEmpty()) {
                q.insertOutbox(owner, MergeStore.CUSTOM_INFO, customFields.toString())
            }
        } else if (addedOrigins.isNotEmpty()) {
            q.journal(owner).executeAsOneOrNull()?.title?.let { storedText ->
                val storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), storedText)
                val existingKeys = storedTitle.origins.map { it.key }.toHashSet()
                val mergedOrigins = storedTitle.origins + addedOrigins.filter { it.key !in existingKeys }
                q.updateJournalTitle(GraphJson.encodeToString(GraphTitle.serializer(), storedTitle.copy(origins = mergedOrigins)), owner)
            }
        }
        title.origins.forEach { origin ->
            val originId = originIds.getValue(origin.key)
            origin.releases.forEach { release -> writeRelease(owner, originId, release, isSync) }
        }
        writeTrackers(owner, title, originIds, fresh)
        if (fresh) {
            val empty = LegacyState(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), JsonArray(emptyList()))
            val now = System.currentTimeMillis()
            q.insertJournal(
                owner, MergeStore.CONVERTED, MergeStoreSwitch.RETIRE.toLong(), 1L, MergeStoreSwitch.PLAN_VERSION.toLong(),
                empty.asJson.toString(), GraphJson.encodeToString(GraphTitle.serializer(), title), now,
            )
            q.insertReceipt(owner, MergeStore.RESTORE, MergeStoreSwitch.RETIRE.toLong(), "", 0L, "", "", now)
        }
        q.setMangaSyncing(isSyncing = 0L, mangaId = owner)
        q.setChaptersSyncing(isSyncing = 0L, mangaId = owner)
        return owner to emptyList()
    }

    private fun Role.isLive() = this == Role.primary || this == Role.attached

    /**
     * The sources of an arrived title, through the steps of an edit made here: a listing that has a row of its own is
     * taken in with its reading, one that was taken out becomes a title of its own again and loses nothing. Unless [whole]
     * the title only gains the sources it does not know.
     */
    private suspend fun Database.takeSources(owner: Long, title: GraphTitle, whole: Boolean, generation: Long?) {
        val q = merge_storeQueries
        fun here() = q.originsOf(owner).executeAsList().associateBy { OriginKey(it.source, it.url) }
        val ownerKey = q.mangaRow(owner, ::rawManga).executeAsOne().values.let { OriginKey(it.source, it.url) }
        val known = here()
        val added = title.origins.filter { origin ->
            val row = known[origin.key]
            origin.role.isLive() && origin.key != ownerKey &&
                if (row == null) {
                    whole || q.mangaIdByKey(origin.key.source, origin.key.url).executeAsOneOrNull() != null
                } else {
                    whole && row.role == Role.detached.name
                }
        }
        if (added.isNotEmpty()) {
            val rows = added.map { q.mangaIdByKey(it.key.source, it.key.url).executeAsOneOrNull() ?: insertRow(listingOf(it)) }
            (edit.attach(owner, rows) as? AttachResult.Refused)?.let { throw CheckFailed(it.reason) }
        }
        if (!whole) return
        val main = title.origins.firstOrNull { it.role == Role.primary }?.key ?: title.owner
        here()[main]?.takeIf { it.role != Role.primary.name && it.role != Role.detached.name }?.let { row ->
            (edit.changeMainSource(owner, row._id) as? ChangeMainSourceResult.Refused)?.let { throw CheckFailed(it.reason) }
        }
        val named = title.origins.filter { it.role != Role.detached }.associateBy { it.key }
        if (named.isNotEmpty()) {
            here().filter { (key, row) -> key !in named && row.role != Role.detached.name }.values.forEach { row ->
                (edit.detach(owner, row._id) as? DetachResult.Refused)?.let { throw CheckFailed(it.reason) }
            }
        }
        val live = here().filterValues { it.role != Role.detached.name }
        val stored = GraphJson.decodeFromString(GraphTitle.serializer(), q.journal(owner).executeAsOne().title)
        val info = title.infoOrigin.takeIf { it in live } ?: stored.infoOrigin
        val settingsDiffer = stored.sortMode != title.sortMode || stored.infoOrigin != info || live.any { (key, row) ->
            named[key]?.let { it.priority != row.priority || it.update != (row.update != 0L) || it.download != (row.download != 0L) } == true
        }
        if (settingsDiffer) {
            val settings = live.mapNotNull { (key, row) ->
                named[key]?.let { OriginSettingUpdate(row._id, it.priority.toInt(), it.update, it.download) }
            }
            (edit.updateSettings(owner, title.sortMode.toInt(), live[info]?._id, settings) as? UpdateSettingsResult.Refused)
                ?.let { throw CheckFailed(it.reason) }
        }
        val written = GraphJson.decodeFromString(GraphTitle.serializer(), q.journal(owner).executeAsOne().title)
        val parent = title.wrapper?.takeIf { written.wrapper == null && q.alias(it.key.source, it.key.url).executeAsOneOrNull() == null }
        val next = written.copy(
            wrapper = written.wrapper ?: parent,
            conflicts = (written.conflicts + title.conflicts).distinct(),
            review = title.review,
        )
        val agreed = generation ?: 1L
        parent?.let { q.upsertAlias(it.key.source, it.key.url, owner, null, null, MergeStore.ATTACHED, agreed) }
        (title.conflicts - written.conflicts.toSet()).forEach {
            q.insertConflict(owner, here()[it.from]?._id, it.field, it.kept?.toString(), it.lost.toString())
        }
        if (next != written) q.updateJournalTitle(GraphJson.encodeToString(GraphTitle.serializer(), next), owner)
        // The steps above counted up as if the reader had made them; both devices hold the number they agreed on.
        merge_editQueries.updateJournalGeneration(agreed, owner)
        merge_editQueries.updateAliasGenerationForOwner(agreed, owner)
    }

    /** The row of a listing that was never here, as its header in the title names it. */
    private fun listingOf(origin: dev.errnolink.tsuzuki.data.merge.graph.Origin): Manga {
        val key = mapOf("source" to JsonPrimitive(origin.key.source), "url" to JsonPrimitive(origin.key.url), "favorite" to JsonPrimitive(false))
        return recordOf(ProtoMessage.MANGA.canonical(JsonObject(origin.header.orEmpty() + key)).withObjectMemo()).getMangaImpl()
    }

    /**
     * Favourite, categories and settings of a title that is converted here already. A sync has decided whose state counts
     * (EXCHANGE.md 4.1), so it is written as it is, unless the title was changed here since. A file never takes a title out
     * of the library.
     */
    private fun Database.writeState(
        owner: Long,
        local: MangaRowValues,
        shown: Manga,
        title: GraphTitle,
        categories: List<BackupCategory>,
        dbCategories: List<Category>,
        isSync: Boolean,
    ) {
        val q = merge_storeQueries
        if (isSync && shown.version < local.version) {
            // Taking a source in put the title in the library; the newer state here says whether it is.
            q.updateMangaState(
                favorite = local.favorite, favoriteModifiedAt = local.favoriteModifiedAt, viewer = local.viewer,
                chapterFlags = local.chapterFlags, dateAdded = local.dateAdded, notes = local.notes,
                lastModifiedAt = local.lastModifiedAt, version = local.version, id = owner,
            )
            return
        }
        val newer = shown.version > local.version || isSync
        q.updateMangaState(
            favorite = if (isSync) shown.favorite else local.favorite || shown.favorite,
            favoriteModifiedAt = if (newer) shown.favoriteModifiedAt ?: local.favoriteModifiedAt else local.favoriteModifiedAt,
            viewer = if (newer) shown.viewerFlags else local.viewer,
            chapterFlags = if (newer) shown.chapterFlags else local.chapterFlags,
            dateAdded = listOf(local.dateAdded, shown.dateAdded).filter { it != 0L }.minOrNull() ?: 0L,
            notes = if (newer) shown.notes else local.notes,
            lastModifiedAt = maxOf(local.lastModifiedAt, shown.lastModifiedAt),
            version = maxOf(local.version, shown.version),
            id = owner,
        )
        if (newer || !local.favorite && shown.favorite) {
            val named = categoryOrders(title).mapNotNull { order ->
                val name = categories.firstOrNull { it.order == order }?.name
                dbCategories.firstOrNull { it.name == name }?.id
            }.distinct()
            if (named.isNotEmpty()) {
                q.deleteCategoryLinksOf(listOf(owner))
                named.forEach { q.insertCategoryLink(owner, it) }
            }
        }
        val present = q.excludedScanlatorsRawOf(listOf(owner)) { _, scanlator -> scanlator }.executeAsList().toSet()
        title.state.texts("excludedScanlators").filter { it !in present }.distinct().forEach { q.insertExcludedScanlator(owner, it) }
        val custom = title.state.only(CUSTOM_FIELDS)
        if (newer && custom.isNotEmpty()) q.insertOutbox(owner, MergeStore.CUSTOM_INFO, custom.toString())
    }

    /** A release goes to its row by origin and exact address; progress takes the larger value, never a sum. */
    private fun Database.writeRelease(owner: Long, originId: Long, release: Release, isSync: Boolean) {
        val q = merge_storeQueries
        val url = release.chapter.text("url").orEmpty()
        val incoming = chapterOf(release.chapter).copy(mangaId = owner)
        val found = q.chapterByOrigin(originId, url).executeAsOneOrNull()
        val chapterId = if (found == null) {
            q.insertChapterRow(
                owner, originId, incoming.url, incoming.name, incoming.scanlator, incoming.read, incoming.bookmark,
                incoming.lastPageRead, incoming.chapterNumber, incoming.sourceOrder, incoming.dateFetch, incoming.dateUpload,
                incoming.lastModifiedAt, incoming.version, 1L, incoming.memo,
            )
            q.lastRowId().executeAsOne()
        } else {
            val merged = RestoredChapterMerge.merge(incoming, localChapter(found._id, url, found), isSync)
            // These writes deliberately silence the owner/version triggers. Count only an actual
            // manual progress change, not another import of the same file or a sync answer.
            val edited = !isSync && (merged.read != found.read || merged.bookmark != found.bookmark ||
                merged.lastPageRead != found.last_page_read)
            val modified = when {
                edited -> System.currentTimeMillis() / 1000
                found.version > incoming.version -> found.last_modified_at
                found.version == incoming.version && !isSync -> maxOf(found.last_modified_at, incoming.lastModifiedAt)
                else -> incoming.lastModifiedAt
            }
            q.setChapterSyncing(isSyncing = 1L, chapterId = found._id)
            q.updateChapterRow(
                owner, originId, merged.name, merged.scanlator, merged.read, merged.bookmark, merged.lastPageRead,
                merged.chapterNumber, merged.sourceOrder, merged.dateFetch, merged.dateUpload, modified,
                if (edited) merged.version + 1 else merged.version, merged.memo, found._id,
            )
            found._id
        }
        val history = release.history ?: return
        if (history.number("lastRead") != 0L || history.number("readDuration") != 0L) {
            q.upsertHistoryMax(chapterId, Date(history.number("lastRead")), history.number("readDuration"))
        }
    }

    /** Every record parked; the active ones on the owner, one per service. On re-restore, merge instead of wiping local trackers. */
    private fun Database.writeTrackers(owner: Long, title: GraphTitle, originIds: Map<OriginKey, Long>, fresh: Boolean) {
        val q = merge_storeQueries
        if (fresh) {
            q.deleteTracksOf(listOf(owner))
            q.deleteParkedTrackersOf(owner)
            val seenServices = HashSet<Long>()
            title.trackerRecords.forEach { held ->
                val syncId = held.record.number("syncId")
                val active = seenServices.add(syncId)
                q.insertParkedTracker(
                    originIds[held.from] ?: originIds.getValue(title.owner), syncId, if (active) 1L else 0L, held.record.toString(),
                )
            }
            title.trackers.forEach { active -> trackColumns(active).insert(this, owner) }
            return
        }
        val existingParked = q.parkedTrackersOf(owner).executeAsList()
            .map { Triple(it.origin_id, it.sync_id, it.record) }
            .toHashSet()
        title.trackerRecords.forEach { held ->
            val originId = originIds[held.from] ?: originIds.getValue(title.owner)
            val syncId = held.record.number("syncId")
            val text = held.record.toString()
            if (Triple(originId, syncId, text) !in existingParked) {
                q.insertParkedTracker(originId, syncId, 0L, text)
            }
        }
        val existingBySync = q.tracksWithIdOf(owner).executeAsList().associateBy { it.sync_id }
        title.trackers.forEach { active ->
            val inc = trackColumns(active)
            val local = existingBySync[inc.syncId]
            if (local == null) {
                inc.insert(this, owner)
            } else {
                val further = inc.lastChapterRead > local.last_chapter_read
                q.updateTrackRow(
                    remoteId = if (local.remote_id != 0L) local.remote_id else inc.remoteId,
                    libraryId = local.library_id?.takeIf { it != 0L } ?: inc.libraryId,
                    title = local.title.ifEmpty { inc.title },
                    lastChapterRead = maxOf(local.last_chapter_read, inc.lastChapterRead),
                    totalChapters = maxOf(local.total_chapters, inc.totalChapters),
                    status = if (further) inc.status else local.status,
                    score = if (local.score != 0.0) local.score else inc.score,
                    remoteUrl = local.remote_url.ifEmpty { inc.remoteUrl },
                    startDate = if (local.start_date != 0L) local.start_date else inc.startDate,
                    finishDate = if (local.finish_date != 0L) local.finish_date else inc.finishDate,
                    private = local.is_private || inc.private,
                    id = local._id,
                )
            }
        }
    }

    private fun Database.insertRow(manga: Manga): Long {
        val q = merge_storeQueries
        q.insertMangaRow(
            manga.source, manga.url, manga.ogArtist, manga.ogAuthor, manga.ogDescription, manga.ogGenre.orEmpty(), manga.ogTitle,
            manga.ogStatus, manga.ogThumbnailUrl, manga.favorite, manga.lastUpdate, manga.nextUpdate, manga.initialized,
            manga.viewerFlags, manga.chapterFlags, manga.coverLastModified, manga.dateAdded, null, manga.updateStrategy, 0L,
            manga.lastModifiedAt, manga.favoriteModifiedAt, manga.version, 1L, manga.notes, manga.memo,
        )
        return q.lastRowId().executeAsOne()
    }

    private fun categoryOrders(title: GraphTitle): List<Long> =
        title.state["categories"]?.let { (it as? JsonArray)?.map { c -> c.jsonPrimitive.long } }.orEmpty()

    @OptIn(ExperimentalSerializationApi::class)
    private fun chapterOf(chapter: JsonObject): Chapter =
        ProtoBuf.decodeFromByteArray(
            BackupChapter.serializer(),
            ProtoMessage.CHAPTER.encode(ProtoMessage.CHAPTER.canonical(chapter).withObjectMemo()),
        ).toChapterImpl()

    private fun localChapter(id: Long, url: String, row: ChapterByOrigin) = Chapter.create().copy(
        id = id, url = url, name = row.name, scanlator = row.scanlator, read = row.read, bookmark = row.bookmark,
        lastPageRead = row.last_page_read, chapterNumber = row.chapter_number, sourceOrder = row.source_order,
        dateFetch = row.date_fetch, dateUpload = row.date_upload, lastModifiedAt = row.last_modified_at, version = row.version,
        memo = row.memo,
    )

    private fun ByteArray.mayCarryManifest(): Boolean =
        size >= MANIFEST_MARKER.length && decodeToString().contains(MANIFEST_MARKER)

    companion object {
        private const val MANIFEST_MARKER = "tsuzukiMerge"

        internal fun forHandler(
            handler: DatabaseHandler,
            folders: FolderTokens = MergeFolders.tokens,
        ): MergeBackup = MergeBackup(
            handler = handler,
            storeProvider = {
                MergeStore(
                    handler = handler,
                    getCategories = GetCategories(CategoryRepositoryImpl(handler)),
                )
            },
            categoriesProvider = { GetCategories(CategoryRepositoryImpl(handler)) },
            folders = folders,
        )
    }
}
