package dev.errnolink.tsuzuki.data.merge.store

import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.MergeGraph
import dev.errnolink.tsuzuki.data.merge.graph.Origin
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage
import dev.errnolink.tsuzuki.data.merge.graph.Release
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.compareUrls
import dev.errnolink.tsuzuki.data.merge.graph.convertMerges
import dev.errnolink.tsuzuki.data.merge.graph.projectMerges
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.MessageDigest

/** One old merged title to the new graph and back, each in one transaction, with chapter ids unchanged. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class MergeStore internal constructor(
    private val handler: DatabaseHandler = Injekt.get(),
    internal val creator: MangaBackupCreator = MangaBackupCreator(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
    private val setCustomMangaInfo: SetCustomMangaInfo = Injekt.get(),
    private val folders: FolderTokens = MergeFolders.tokens,
    private val covers: MergeCovers = MergeCovers(),
) {

    /** Every old merged title with its address, for the runner. */
    suspend fun parents(): List<Pair<Long, String>> = handler.awaitList {
        merge_storeQueries.parents(MERGED_SOURCE_ID) { id, url -> id to url }
    }

    /** Those of them the reader sees in the library. */
    suspend fun parentsInLibrary(): List<Long> = handler.awaitList { merge_storeQueries.parentsInLibrary(MERGED_SOURCE_ID) }

    /**
     * Converts the group of one old merged title. Nothing is written without [backup], a backup made now and
     * verified. A title that waits for the reader's answer is not converted (O8). [stopAfterStage] is for tests.
     */
    suspend fun convert(parentId: Long, backup: BackupReceipt?, stopAfterStage: Int? = null): Conversion =
        handler.await(inTransaction = true) { convertLocked(parentId, backup, stopAfterStage) }

    /** Puts a converted title back into its old rows, with the ids they had. False when there is nothing to go back to. */
    suspend fun revert(ownerId: Long, stopAfterStage: Int? = null): Boolean =
        handler.await(inTransaction = true) { revertLocked(ownerId, stopAfterStage) }

    /** Does the work a commit left for after it. Called once the transaction is in the database. */
    suspend fun finishWork(ownerId: Long) {
        val jobs = handler.awaitList { merge_storeQueries.outboxOf(ownerId) { id, kind, payload -> Triple(id, kind, payload) } }
        jobs.forEach { (id, kind, payload) ->
            val content = Json.parseToJsonElement(payload).jsonObject
            when (kind) {
                CUSTOM_INFO -> {
                    val targetId = content.nullableLong(TARGET_ID) ?: ownerId
                    setCustomMangaInfo.set(customInfo(targetId, content))
                }
                COVER -> covers.toOwner(content.number(PARENT), ownerId)
                COVER_BACK -> covers.back(content.number(PARENT), ownerId)
            }
            handler.await(true) { merge_storeQueries.finishOutbox(id) }
        }
    }

    /** Finishes what a crash between a commit and its [finishWork] left open. */
    suspend fun finishOpenWork() {
        handler.awaitList { merge_storeQueries.openOutbox { _, owner, _, _ -> owner } }.distinct().forEach { finishWork(it) }
    }

    /** A converted title as the database holds it now: live state, trackers, origins, releases, and preserved variants. */
    internal suspend fun title(ownerId: Long): GraphTitle? = handler.await(inTransaction = true) {
        val stored = merge_storeQueries.journal(ownerId).executeAsOneOrNull()?.title ?: return@await null
        readTitle(ownerId, GraphJson.decodeFromString(GraphTitle.serializer(), stored), includeLiveState = true)
    }

    suspend fun convertedOwnerIds(): List<Long> = handler.awaitList { merge_storeQueries.convertedOwnerIds() }

    // ---- convert -------------------------------------------------------------------------------

    private suspend fun Database.convertLocked(parentId: Long, backup: BackupReceipt?, stop: Int?): Conversion {
        val q = merge_storeQueries
        if (backup == null || !backup.verified) return Conversion.Refused(BACKUP)
        // A row that was broken before is no fault of this title, and must not keep every title from moving.
        val brokenBefore = q.foreignKeyViolations().executeAsList().size
        val parent = manga(parentId)
        if (parent == null) {
            q.aliasByLegacyId(parentId).executeAsOneOrNull()?.let {
                if (it.state == ATTACHED && q.journal(it.manga_id).executeAsOneOrNull() != null) return Conversion.AlreadyDone(it.manga_id)
            }
            return Conversion.Refused(NO_PARENT)
        }
        if (parent.source != MERGED_SOURCE_ID) return Conversion.Refused(NO_PARENT)
        val edges = q.mergedEdgesOf(parentId).executeAsList()
        val parts = edges.mapNotNull { edge ->
            edge.manga_id ?: q.mangaIdByKey(edge.manga_source, edge.manga_url).executeAsOneOrNull()
        }.filter { it != parentId }.distinct().mapNotNull { manga(it) }
        val ids = listOf(parentId) + parts.map { it.id }
        // The records below are this group's only, so a listing another merged title names too has to be asked for here (G6).
        val groupKeys = (
            parts.map { OriginKey(it.source, it.url) } +
                edges.filter { !(it.manga_source == MERGED_SOURCE_ID && it.manga_url == parent.url) }
                    .map { OriginKey(it.manga_source, it.manga_url) }
            ).distinct()
        if (q.countOtherMerges(parentId, ids).executeAsOne() > 0L ||
            groupKeys.any { key -> q.countOtherMergesByKey(parentId, key.source, key.url).executeAsOne() > 0L }
        ) {
            return Conversion.Refused("$QUARANTINE:sharedPart")
        }

        // 1. Claim, under the write lock: everything as it is now.
        val categories = getCategories.await()
        val legacy = readLegacy(ids)
        val rows = legacy.mangas
        val byManga = legacy.chapters.groupBy { it.mangaId }
        val parentChapters = byManga[parentId].orEmpty()
        val pageTotals = pageTotals(legacy.chapters.map { it.id })
        // The owner this device chose for that old title earlier (O1), when the title is still among its parts.
        val decided = q.alias(MERGED_SOURCE_ID, parent.url).executeAsOneOrNull()?.takeIf { it.state == OWNER }
        val owners = decided
            ?.let { alias ->
                manga(alias.manga_id)?.takeIf { it.source != MERGED_SOURCE_ID }?.let { OriginKey(it.source, it.url) }
                    ?: q.originsOf(alias.manga_id).executeAsList().firstOrNull { origin -> origin.role == Role.primary.name }
                        ?.let { OriginKey(it.source, it.url) }
            }
            ?.let { mapOf(OriginKey(MERGED_SOURCE_ID, parent.url) to it) }
            .orEmpty()
        val graph = convertMerges(JsonObject(mapOf("backupManga" to legacy.records)), owners)
        val title = when {
            graph.quarantine.isNotEmpty() ->
                return Conversion.Refused("$QUARANTINE:${graph.quarantine.joinToString(",") { it.reason }}")
            graph.retired.isNotEmpty() -> return Conversion.Refused(RETIRED)
            graph.titles.size != 1 -> return Conversion.Refused(NOT_ONE_TITLE)
            else -> graph.titles.single()
        }
        if (title.review.isNotEmpty()) return Conversion.Refused("$REVIEW:${title.review.joinToString(",")}")
        val wrapper = title.wrapper ?: return Conversion.Refused(NO_WRAPPER)
        val owner = rows.firstOrNull { it.values.let { v -> OriginKey(v.source, v.url) } == title.owner }
            ?: return Conversion.Refused(OWNER_MISSING)
        val ownerId = owner.id

        // Which chapter row is which release, before anything moves.
        val chapterId = HashMap<OriginKey, Map<String, Long>>()
        for (origin in title.origins) {
            val row = rows.firstOrNull { OriginKey(it.values.source, it.values.url) == origin.key } ?: continue
            val mine = byManga[row.id].orEmpty()
            val byUrl = mine.groupBy { it.url }
            if (byUrl.values.any { it.size != 1 } || mine.size != origin.releases.size ||
                origin.releases.any { byUrl[it.chapter.text("url").orEmpty()] == null }
            ) {
                return Conversion.Refused(RELEASES)
            }
            chapterId[origin.key] = byUrl.mapValues { it.value.single().id }
        }
        if (title.recovery.map { it.url }.toSet() != parentChapters.map { it.url }.toSet() ||
            parentChapters.groupBy { it.url }.values.any { it.size != 1 }
        ) {
            return Conversion.Refused(RECOVERY)
        }

        // Triggers that count a change for sync stay quiet while the rows move.
        rows.forEach { q.setMangaSyncing(isSyncing = 1L, mangaId = it.id) }
        legacy.chapters.forEach { q.setChapterSyncing(isSyncing = 1L, chapterId = it.id) }
        stop?.let { if (it <= MergeStoreSwitch.CLAIM) throw StoppedAfterStage(MergeStoreSwitch.CLAIM) }

        // 2 and 3. Membership and metadata on the owner's own row: the title's state over the owner's header.
        val primary = title.origins.first { it.role == Role.primary }
        val header = primary.header ?: return Conversion.Refused(OWNER_HEADER)
        val shown = shownAs(title, header)
        val kept = owner.values
        q.updateMangaRow(
            source = shown.source, url = shown.url, artist = shown.ogArtist, author = shown.ogAuthor,
            description = shown.ogDescription, genre = shown.ogGenre, title = shown.ogTitle, status = shown.ogStatus,
            thumbnailUrl = shown.ogThumbnailUrl, favorite = shown.favorite, lastUpdate = kept.lastUpdate,
            nextUpdate = kept.nextUpdate, initialized = shown.initialized, viewer = shown.viewerFlags,
            chapterFlags = shown.chapterFlags, coverLastModified = kept.coverLastModified, dateAdded = shown.dateAdded,
            filteredScanlators = kept.filteredScanlators, updateStrategy = shown.updateStrategy,
            calculateInterval = kept.calculateInterval, lastModifiedAt = shown.lastModifiedAt,
            favoriteModifiedAt = shown.favoriteModifiedAt, version = shown.version, isSyncing = 1L, notes = shown.notes,
            memo = shown.memo, id = ownerId,
        )
        stop?.let { if (it <= MergeStoreSwitch.MEMBERSHIP) throw StoppedAfterStage(MergeStoreSwitch.MEMBERSHIP) }
        q.deleteCategoryLinksOf(listOf(ownerId))
        // A record names a category by its order. Two may share one, so only categories the group is in count.
        val linked = legacy.links.map { it.categoryId }.toSet()
        categoryOrders(title).distinct().forEach { order ->
            val found = categories.filter { it.order == order && it.id in linked }
            if (found.isEmpty()) throw CheckFailed("category $order is gone")
            found.forEach { q.insertCategoryLink(ownerId, it.id) }
        }
        q.deleteExcludedScanlatorsOf(listOf(ownerId))
        title.state.texts("excludedScanlators").forEach { q.insertExcludedScanlator(ownerId, it) }
        stop?.let { if (it <= MergeStoreSwitch.METADATA) throw StoppedAfterStage(MergeStoreSwitch.METADATA) }

        // 4. Releases: every chapter row stays, with its id, on the owner and under its origin.
        q.clearOriginLegacyIds(ids)
        val originIds = LinkedHashMap<OriginKey, Long>()
        for (origin in title.origins) {
            val row = rows.firstOrNull { OriginKey(it.values.source, it.values.url) == origin.key }
            val (sourceDir, titleDir) = row?.let { folders.of(it.values.source, it.values.title) } ?: (null to null)
            q.insertOrigin(
                ownerId, origin.key.source, origin.key.url, origin.role.name.lowercase(), row?.values?.title, row?.id,
                sourceDir, titleDir, origin.priority, if (origin.update) 1L else 0L, if (origin.download) 1L else 0L, null,
            )
            val originId = q.lastRowId().executeAsOne()
            originIds[origin.key] = originId
            origin.releases.forEach { release ->
                q.moveChapter(ownerId, originId, chapterId.getValue(origin.key).getValue(release.chapter.text("url").orEmpty()))
            }
        }
        // Rows that lay on the merged title itself stay whole, on the owner and in no origin (R7).
        parentChapters.forEach { q.moveChapter(ownerId, null, it.id) }
        title.recovery.forEach {
            q.upsertRecovery(ownerId, it.url, it.chapters.array().toString(), it.history.array().toString())
        }
        stop?.let { if (it <= MergeStoreSwitch.RELEASES) throw StoppedAfterStage(MergeStoreSwitch.RELEASES) }

        // 5. History: by chapter id, so no row moves. Compared below.
        stop?.let { if (it <= MergeStoreSwitch.HISTORY) throw StoppedAfterStage(MergeStoreSwitch.HISTORY) }

        // 6. Trackers: every record parked, one active per service on the owner.
        q.deleteTracksOf(listOf(ownerId))
        val seenServices = HashSet<Long>()
        title.trackerRecords.forEach { held ->
            val syncId = held.record.number("syncId")
            val active = seenServices.add(syncId)
            q.insertParkedTracker(
                originIds[held.from] ?: originIds.getValue(title.owner), syncId, if (active) 1L else 0L, held.record.toString(),
            )
        }
        title.trackers.forEach { active -> trackColumns(active).insert(this, ownerId) }
        stop?.let { if (it <= MergeStoreSwitch.TRACKERS) throw StoppedAfterStage(MergeStoreSwitch.TRACKERS) }

        // 7. References: every key and row id of the group leads to the title; files stay where they are.
        q.clearAliasLegacyIds(ids)
        title.origins.forEach { origin ->
            q.upsertAlias(
                origin.key.source, origin.key.url, ownerId, originIds.getValue(origin.key),
                rows.firstOrNull { OriginKey(it.values.source, it.values.url) == origin.key }?.id, ATTACHED, 1L,
            )
        }
        q.upsertAlias(MERGED_SOURCE_ID, wrapper.key.url, ownerId, null, parentId, ATTACHED, 1L)
        title.conflicts.forEach { q.insertConflict(ownerId, originIds[it.from], it.field, it.kept?.toString(), it.lost.toString()) }
        val customFields = title.state.only(CUSTOM_FIELDS)
        if (customFields.isNotEmpty() || getCustomMangaInfo.get(ownerId) != null) {
            q.insertOutbox(ownerId, CUSTOM_INFO, customFields.toString())
        }
        rows.filter { it.id != ownerId }.forEach { removed ->
            if (getCustomMangaInfo.get(removed.id) != null) {
                q.insertOutbox(ownerId, CUSTOM_INFO, JsonObject(mapOf(TARGET_ID to JsonPrimitive(removed.id))).toString())
            }
        }
        q.insertOutbox(ownerId, COVER, parentOnly(parentId))
        stop?.let { if (it <= MergeStoreSwitch.REFERENCES) throw StoppedAfterStage(MergeStoreSwitch.REFERENCES) }

        // 8. Retire: compare before the old rows go.
        val stored = GraphJson.encodeToString(GraphTitle.serializer(), title)
        val after = readTitle(ownerId, title, includeLiveState = false)
        difference(bare(title), bare(after))?.let { throw CheckFailed("the rows differ from the plan at $it") }
        compareReader(ownerId, title)
        if (pageTotals != pageTotals(legacy.chapters.map { it.id })) throw CheckFailed("page totals moved")
        q.deleteMangaRows(rows.filter { it.id != ownerId }.map { it.id })
        if (q.foreignKeyViolations().executeAsList().size > brokenBefore) {
            throw CheckFailed("a foreign key broke")
        }
        if (q.journal(ownerId).executeAsOneOrNull() != null) throw CheckFailed("the owner was converted already")
        q.setMangaSyncing(isSyncing = owner.isSyncing, mangaId = ownerId)
        legacy.chapters.forEach { q.setChapterSyncing(isSyncing = it.isSyncing, chapterId = it.id) }
        stop?.let { if (it <= MergeStoreSwitch.RETIRE) throw StoppedAfterStage(MergeStoreSwitch.RETIRE) }

        val now = System.currentTimeMillis()
        val beforeDigest = digest(legacy.asJson.toString())
        q.insertJournal(ownerId, CONVERTED, MergeStoreSwitch.RETIRE.toLong(), 1L, MergeStoreSwitch.PLAN_VERSION.toLong(), legacy.asJson.toString(), stored, now)
        q.insertReceipt(
            ownerId, CONVERT, MergeStoreSwitch.RETIRE.toLong(), Json.encodeToString(BackupReceipt.serializer(), backup),
            backup.dbGeneration, beforeDigest, digest(stored), now,
        )
        return Conversion.Converted(ownerId, legacy.chapters.size, legacy.tracks.size)
    }

    // ---- the way back --------------------------------------------------------------------------

    private fun Database.revertLocked(ownerId: Long, stop: Int?): Boolean {
        val q = merge_storeQueries
        val brokenBefore = q.foreignKeyViolations().executeAsList().size
        val row = q.journal(ownerId).executeAsOneOrNull() ?: return false
        val legacy = LegacyState.fromJson(Json.parseToJsonElement(row.legacy).jsonObject)
        if (!legacy.hasRows) return false
        val title = GraphJson.decodeFromString(GraphTitle.serializer(), row.title)
        val owner = legacy.mangas.single { it.id == ownerId }
        val others = legacy.mangas.filter { it.id != ownerId }
        // A row that took an old id since is somebody else's: nothing is written.
        if (q.mangasByIds(others.map { it.id }, ::rawManga).executeAsList().isNotEmpty()) return false
        val parentId = legacy.mangas.firstOrNull { it.values.source == MERGED_SOURCE_ID }?.id ?: return false
        val parentLegacy = legacy.mangas.single { it.id == parentId }

        // Read live post-conversion state on the owner before overwriting rows, so normal use since conversion is kept.
        val liveOwner = q.mangaRow(ownerId, ::rawManga).executeAsOne()
        val liveTracks = q.tracksRawOf(listOf(ownerId)) { mangaId, syncId, remoteId, libraryId, titleText, lastChapterRead, totalChapters, status, score, remoteUrl, startDate, finishDate, private ->
            LegacyTrack(
                mangaId,
                TrackColumns(syncId, remoteId, libraryId, titleText, lastChapterRead, totalChapters, status, score, remoteUrl, startDate, finishDate, private),
            )
        }.executeAsList()
        val liveCategoryIds = q.categoryLinksOf(listOf(ownerId)) { _, categoryId -> categoryId }.executeAsList().toSet()
        val existingCategoryIds = q.allCategoryIds().executeAsList().toSet()
        val liveScanlators = q.excludedScanlatorsRawOf(listOf(ownerId)) { _, scanlator -> scanlator }.executeAsList().toSet()
        val hasOpenCustomOutbox = q.outboxOf(ownerId) { _, kind, _ -> kind }.executeAsList().any { it == CUSTOM_INFO }
        val liveCustom = getCustomMangaInfo.get(ownerId)

        val primaryHeader = title.origins.firstOrNull { it.role == Role.primary }?.header
        val convShown = primaryHeader?.let {
            recordOf(ProtoMessage.MANGA.canonical(JsonObject(it.without(STATE_FIELDS) + title.state)).withObjectMemo()).getMangaImpl()
        }
        val convScanlators = title.state.texts("excludedScanlators").toSet()
        val convCustom = customInfo(ownerId, title.state.only(CUSTOM_FIELDS))
        val convTracksBySyncId = title.trackers.associate { it.number("syncId") to trackColumns(it) }
        val convCategoryIds = legacy.links.map { it.categoryId }.filter { it in existingCategoryIds }.toSet()

        val notesChanged = convShown != null && liveOwner.values.notes != convShown.notes
        val viewerChanged = convShown != null && liveOwner.values.viewer != convShown.viewerFlags
        val flagsChanged = convShown != null && liveOwner.values.chapterFlags != convShown.chapterFlags
        val favChanged = convShown != null && liveOwner.values.favorite != convShown.favorite

        fun withPostConversionEdits(row: RawManga): RawManga {
            val v = row.values
            val updatedFavorite = if (favChanged && (row.id == parentId || !liveOwner.values.favorite)) liveOwner.values.favorite else v.favorite
            val updatedNotes = if (row.id == parentId && notesChanged) liveOwner.values.notes else v.notes
            val updatedViewer = if (row.id == parentId && viewerChanged) liveOwner.values.viewer else v.viewer
            val updatedFlags = if (row.id == parentId && flagsChanged) liveOwner.values.chapterFlags else v.chapterFlags
            if (updatedFavorite == v.favorite && updatedNotes == v.notes && updatedViewer == v.viewer && updatedFlags == v.chapterFlags) return row
            return RawManga(
                row.id,
                MangaRowValues(
                    v.source, v.url, v.artist, v.author, v.description, v.genre, v.title, v.status, v.thumbnailUrl,
                    updatedFavorite, v.lastUpdate, v.nextUpdate, v.initialized, updatedViewer, updatedFlags,
                    v.coverLastModified, v.dateAdded, v.filteredScanlators, v.updateStrategy, v.calculateInterval,
                    v.lastModifiedAt, v.favoriteModifiedAt, v.version, v.isSyncing, updatedNotes, v.memo,
                ),
                row.isSyncing,
            )
        }

        val expectedOwner = withPostConversionEdits(owner)
        val expectedOthers = others.map(::withPostConversionEdits)
        val expectedMangas = (listOf(expectedOwner) + expectedOthers).sortedBy { it.id }

        q.setMangaSyncing(isSyncing = 1L, mangaId = ownerId)
        q.setChaptersSyncing(isSyncing = 1L, mangaId = ownerId)
        val nowChapters = q.chaptersOf(ownerId).executeAsList().map { RawChapter(it._id, ownerId, it.url, it.is_syncing) }
        stop?.let { if (it <= 1) throw StoppedAfterStage(1) }

        // The rows of the merged title and of the parts, with the ids they had.
        expectedOthers.forEach { insertWithId(it, syncing = 1L) }
        stop?.let { if (it <= 2) throw StoppedAfterStage(2) }

        // Every release back to the row of its origin. An origin that had no row and has releases now, because
        // something was refreshed while the title was converted, gets a listing row of its own: an old app sees it
        // as a part of the merged title, which is what it is.
        val onOwner = q.chapterRows(ownerId).executeAsList()
        val recovery = q.recoveryOf(ownerId).executeAsList().map { it.url }.toSet()
        val synthTargets = LinkedHashMap<OriginKey, Long>()
        val dbOrigins = q.originsOf(ownerId).executeAsList()
        dbOrigins.forEach { origin ->
            val mine = onOwner.filter { it.origin_id == origin._id }
            if (mine.isEmpty()) return@forEach
            val key = OriginKey(origin.source, origin.url)
            val target = origin.legacy_manga_id ?: run {
                val created = title.origins.firstOrNull { it.key == key }?.header
                    ?.let { recordOf(it.withObjectMemo()).getMangaImpl() }
                    ?.let { insert(valuesOf(it, favorite = false), favorite = false, syncing = 0L) }
                    ?: insert(
                        MangaRowValues(
                            source = origin.source, url = origin.url, artist = null, author = null, description = null,
                            genre = emptyList(), title = origin.title ?: origin.url, status = 0L, thumbnailUrl = null,
                            favorite = false, lastUpdate = 0L, nextUpdate = 0L, initialized = false, viewer = 0L,
                            chapterFlags = 0L, coverLastModified = 0L, dateAdded = 0L, filteredScanlators = null,
                            updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 0L,
                            favoriteModifiedAt = null, version = 0L, isSyncing = false, notes = "", memo = JsonObject(emptyMap()),
                        ),
                        favorite = false,
                        syncing = 0L,
                    )
                synthTargets[key] = created
                created
            }
            mine.forEach { q.moveChapter(target, null, it._id) }
        }
        onOwner.filter { it.origin_id == null && it.url in recovery }.forEach { q.moveChapter(parentId, null, it._id) }
        stop?.let { if (it <= 3) throw StoppedAfterStage(3) }

        val all = legacy.mangas.map { it.id }
        update(expectedOwner, syncing = 1L)
        q.deleteTracksOf(all)
        val liveTracksBySyncId = liveTracks.associateBy { it.columns.syncId }
        val updatedSyncIds = HashSet<Long>()
        legacy.tracks.forEach { track ->
            val syncId = track.columns.syncId
            val live = liveTracksBySyncId[syncId]
            val conv = convTracksBySyncId[syncId]
            val changed = live != null && (conv == null || live.columns.asJson != conv.asJson)
            if (changed && updatedSyncIds.add(syncId) && (track.mangaId == parentId || legacy.tracks.none { it.mangaId == parentId && it.columns.syncId == syncId })) {
                live!!.columns.insert(this, track.mangaId)
            } else {
                track.columns.insert(this, track.mangaId)
            }
        }
        val legacySyncIds = legacy.tracks.map { it.columns.syncId }.toSet()
        liveTracks.filter { it.columns.syncId !in legacySyncIds }.forEach { it.columns.insert(this, parentId) }

        q.deleteCategoryLinksOf(all)
        val removedCategories = convCategoryIds - liveCategoryIds
        val addedCategories = (liveCategoryIds - convCategoryIds).filter { it in existingCategoryIds }
        val insertedLinks = HashSet<Pair<Long, Long>>()
        legacy.links.filter { it.categoryId in existingCategoryIds && it.categoryId !in removedCategories }.forEach {
            if (insertedLinks.add(it.mangaId to it.categoryId)) q.insertCategoryLink(it.mangaId, it.categoryId)
        }
        addedCategories.forEach { catId ->
            if (insertedLinks.add(parentId to catId)) q.insertCategoryLink(parentId, catId)
        }

        q.deleteExcludedScanlatorsOf(all)
        if (liveScanlators == convScanlators) {
            legacy.scanlators.forEach { q.insertExcludedScanlator(it.mangaId, it.scanlator) }
        } else {
            val keptScanlators = legacy.scanlators.filter { it.scanlator in liveScanlators }
            keptScanlators.forEach { q.insertExcludedScanlator(it.mangaId, it.scanlator) }
            val onParent = keptScanlators.filter { it.mangaId == parentId }.map { it.scanlator }.toSet()
            liveScanlators.filter { it !in onParent }.forEach { q.insertExcludedScanlator(parentId, it) }
        }

        q.deleteMergedRowsOfMerge(all)
        val linkedKeys = HashSet<OriginKey>()
        legacy.refs.forEach {
            val key = OriginKey(it.mangaSource, it.mangaUrl)
            val resolvedId = it.mangaId ?: synthTargets[key]
            linkedKeys += key
            q.insertMergedRow(it.infoManga, it.getChapterUpdates, it.chapterSortMode, it.chapterPriority, it.downloadChapters, it.mergeId, it.mergeUrl, resolvedId, it.mangaUrl, it.mangaSource)
        }
        synthTargets.forEach { (key, target) ->
            if (key !in linkedKeys) {
                val origin = dbOrigins.firstOrNull { OriginKey(it.source, it.url) == key }
                q.insertMergedRow(
                    false, origin?.update == 1L, 0L, origin?.priority ?: 0L, origin?.download == 1L,
                    parentId, parentLegacy.values.url, target, key.url, key.source,
                )
            }
        }
        q.deleteSearchMetadataOf(all)
        q.deleteSearchTagsOf(all)
        q.deleteSearchTitlesOf(all)
        legacy.metadata.forEach { meta ->
            q.insertSearchMetadata(meta.mangaId, meta.uploader, meta.extra, meta.indexedExtra, meta.extraVersion)
            meta.tags.forEach { q.insertSearchTag(meta.mangaId, it.namespace, it.name, it.type) }
            meta.titles.forEach { q.insertSearchTitle(meta.mangaId, it.title, it.type) }
        }
        stop?.let { if (it <= 4) throw StoppedAfterStage(4) }

        // The new form goes; the owner the reader chose stays written down (O1).
        q.deleteOriginsOf(ownerId)
        q.deleteRecoveryOf(ownerId)
        q.deleteAliasesOf(ownerId)
        q.deleteOutbox(ownerId)
        title.wrapper?.let { q.upsertAlias(MERGED_SOURCE_ID, it.key.url, ownerId, null, parentId, OWNER, 1L) }
        val ownerRecord = legacy.records.firstOrNull { (it as? JsonObject)?.key() == title.owner } as? JsonObject
        val parentRecord = legacy.records.firstOrNull { (it as? JsonObject)?.key() == OriginKey(MERGED_SOURCE_ID, parentLegacy.values.url) } as? JsonObject
        val ownerCustomFields = ownerRecord?.only(CUSTOM_FIELDS) ?: JsonObject(emptyMap())
        if (ownerCustomFields.isNotEmpty() || liveCustom != null) {
            q.insertOutbox(ownerId, CUSTOM_INFO, ownerCustomFields.toString())
        }
        val convCustomEmpty = convCustom.isEmpty()
        val customChanged = !hasOpenCustomOutbox && (liveCustom?.copy(id = 0L) != convCustom.takeUnless { convCustomEmpty }?.copy(id = 0L))
        if (customChanged) {
            q.insertOutbox(ownerId, CUSTOM_INFO, customInfoJson(liveCustom, targetId = parentId).toString())
        } else {
            val parentCustomFields = parentRecord?.only(CUSTOM_FIELDS) ?: JsonObject(emptyMap())
            if (parentCustomFields.isNotEmpty()) {
                q.insertOutbox(ownerId, CUSTOM_INFO, JsonObject(parentCustomFields + (TARGET_ID to JsonPrimitive(parentId))).toString())
            }
        }
        q.insertOutbox(ownerId, COVER_BACK, parentOnly(parentId))
        stop?.let { if (it <= 5) throw StoppedAfterStage(5) }

        // Compare: the rows match expected post-revert state, surviving chapters are where they belong, nothing breaks a foreign key.
        val rowsNow = q.mangasByIds(all, ::rawManga).executeAsList().sortedBy { it.id }
        // The sync flag is set while the rows move and put back below.
        fun RawManga.plain() = asJson.without(listOf("isSyncing"))
        if (rowsNow.map { it.plain() } != expectedMangas.map { it.plain() }) {
            throw CheckFailed("the manga rows are not the old ones")
        }
        val survivingIds = nowChapters.map { it.id }.toSet()
        val oldChapters = legacy.chapters.associateBy { it.id }
        oldChapters.values.filter { it.id in survivingIds }.forEach { old ->
            q.chaptersOf(old.mangaId).executeAsList().firstOrNull { it._id == old.id }
                ?: throw CheckFailed("chapter ${old.id} is not where it was")
        }
        if (q.foreignKeyViolations().executeAsList().size > brokenBefore) throw CheckFailed("a foreign key broke")
        q.setMangaSyncing(isSyncing = owner.isSyncing, mangaId = ownerId)
        legacy.mangas.forEach { if (it.id != ownerId) q.setMangaSyncing(isSyncing = it.isSyncing, mangaId = it.id) }
        nowChapters.forEach { q.setChapterSyncing(isSyncing = oldChapters[it.id]?.isSyncing ?: 0L, chapterId = it.id) }
        q.deleteJournal(ownerId)
        q.insertReceipt(ownerId, REVERT, 5, "", 0L, digest(row.legacy), digest(legacy.asJson.toString()), System.currentTimeMillis())
        stop?.let { if (it <= 6) throw StoppedAfterStage(6) }
        return true
    }

    // ---- reading -------------------------------------------------------------------------------

    /** The group as it is now: every row the conversion changes, and the records as the app's own backup writes them. */
    private suspend fun Database.readLegacy(ids: List<Long>): LegacyState {
        val q = merge_storeQueries
        val rows = q.mangasByIds(ids, ::rawManga).executeAsList()
        val chapters = ids.flatMap { id -> q.chaptersOf(id).executeAsList().map { RawChapter(it._id, id, it.url, it.is_syncing) } }
        val tracks = q.tracksRawOf(ids) { mangaId, syncId, remoteId, libraryId, title, lastChapterRead, totalChapters, status, score, remoteUrl, startDate, finishDate, private ->
            LegacyTrack(
                mangaId,
                TrackColumns(syncId, remoteId, libraryId, title, lastChapterRead, totalChapters, status, score, remoteUrl, startDate, finishDate, private),
            )
        }.executeAsList()
        val tags = q.searchTagsOf(ids).executeAsList()
        val titles = q.searchTitlesOf(ids).executeAsList()
        val metadata = q.searchMetadataOf(ids).executeAsList().map { meta ->
            LegacyMetadata(
                meta.manga_id, meta.uploader, meta.extra, meta.indexed_extra, meta.extra_version,
                tags.filter { it.manga_id == meta.manga_id }.map { LegacyTag(it.namespace, it.name, it.type) },
                titles.filter { it.manga_id == meta.manga_id }.map { LegacyTitle(it.title, it.type) },
            )
        }
        val records = creator(ids.mapNotNull { manga(it) }, BackupOptions()).map(::recordJson)
        return LegacyState(
            rows, chapters, tracks,
            q.categoryLinksOf(ids) { mangaId, categoryId -> LegacyLink(mangaId, categoryId) }.executeAsList(),
            q.excludedScanlatorsRawOf(ids) { mangaId, scanlator -> LegacyScanlator(mangaId, scanlator) }.executeAsList(),
            q.mergedRowsOfMerge(ids) { infoManga, getChapterUpdates, chapterSortMode, chapterPriority, downloadChapters, mergeId, mergeUrl, mangaId, mangaUrl, mangaSource ->
                LegacyRef(infoManga, getChapterUpdates, chapterSortMode, chapterPriority, downloadChapters, mergeId, mergeUrl, mangaId, mangaUrl, mangaSource)
            }.executeAsList(),
            metadata,
            records.array(),
        )
    }

    private fun Database.manga(id: Long): Manga? = mangasQueries.getMangaById(id, MangaMapper::mapManga).executeAsOneOrNull()

    private fun Database.pageTotals(chapterIds: List<Long>): Map<Long, Long> {
        if (chapterIds.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Long, Long>(chapterIds.size)
        chapterIds.chunked(500).forEach { chunk ->
            merge_storeQueries.pageTotalsOfChapters(chunk) { chapterId, total -> chapterId to total }
                .executeAsList()
                .forEach { (id, total) -> out[id] = total }
        }
        return out
    }

    /** The stored title with its releases, live origins, preserved variants, and (for export) live state and trackers. */
    private suspend fun Database.readTitle(ownerId: Long, stored: GraphTitle, includeLiveState: Boolean): GraphTitle {
        val q = merge_storeQueries
        val dbOrigins = q.originsOf(ownerId).executeAsList()
        val storedOriginsByKey = stored.origins.associateBy { it.key }
        val rows = q.chapterRows(ownerId).executeAsList()
        val history = q.historyOfManga(ownerId) { chapterId, lastRead, timeRead -> Triple(chapterId, lastRead, timeRead) }
            .executeAsList().associate { (chapterId, lastRead, timeRead) -> chapterId to (lastRead to timeRead) }

        val origins = if (dbOrigins.isEmpty()) {
            stored.origins
        } else {
            dbOrigins.map { dbOrigin ->
                val key = OriginKey(dbOrigin.source, dbOrigin.url)
                val prevOrigin = storedOriginsByKey[key]
                val prevReleases = prevOrigin?.releases.orEmpty().associateBy { it.chapter.text("url").orEmpty() }
                val releases = rows.filter { it.origin_id != null && it.origin_id == dbOrigin._id }
                    .map { row ->
                        val prev = prevReleases[row.url]
                        var chapter = chapterJson(
                            row.url, row.name, row.scanlator, row.read, row.bookmark, row.last_page_read, row.chapter_number,
                            row.source_order, row.date_fetch, row.date_upload, row.last_modified_at, row.version, row.memo,
                        )
                        val prevMemo = prev?.chapter?.text("memo")
                        if (row.memo.isEmpty() && prevMemo != null && runCatching { Json.parseToJsonElement(prevMemo) is JsonObject }.getOrDefault(false).not()) {
                            chapter = JsonObject(chapter + ("memo" to JsonPrimitive(prevMemo)))
                        }
                        Release(
                            chapter = chapter,
                            history = history[row._id]?.let { (lastRead, timeRead) -> historyJson(row.url, lastRead ?: 0L, timeRead) },
                            chapterVariants = prev?.chapterVariants.orEmpty(),
                            historyVariants = prev?.historyVariants.orEmpty(),
                        )
                    }
                    .sortedWith { a, b -> compareUrls(a.chapter.text("url").orEmpty(), b.chapter.text("url").orEmpty()) }
                val role = runCatching { Role.valueOf(dbOrigin.role) }.getOrDefault(prevOrigin?.role ?: Role.attached)
                val base = prevOrigin ?: Origin(
                    key = key,
                    role = role,
                    update = dbOrigin.update == 1L,
                    download = dbOrigin.download == 1L,
                    priority = dbOrigin.priority,
                    header = dbOrigin.title?.let {
                        JsonObject(mapOf("source" to JsonPrimitive(dbOrigin.source), "url" to JsonPrimitive(dbOrigin.url), "title" to JsonPrimitive(it)))
                    },
                )
                base.copy(
                    role = role,
                    update = dbOrigin.update == 1L,
                    download = dbOrigin.download == 1L,
                    priority = dbOrigin.priority,
                    releases = releases,
                )
            }.sortedWith(compareBy<Origin>({ it.role != Role.primary }, { it.priority }, { it.key }))
        }
        if (!includeLiveState) return stored.copy(origins = origins)

        val liveManga = manga(ownerId) ?: return stored.copy(origins = origins)
        val liveRecord = recordJson(creator(listOf(liveManga), BackupOptions()).single())
        val sortedCats = liveRecord["categories"]?.jsonArray?.distinct()?.sortedBy { it.jsonPrimitive.long }?.let { JsonArray(it) }
        val liveStateFields = liveRecord.only(STATE_FIELDS).let { fields ->
            if (sortedCats != null) JsonObject(fields + ("categories" to sortedCats)) else fields
        }
        val liveState = JsonObject(ProtoMessage.MANGA.canonical(liveStateFields) + ("favorite" to JsonPrimitive(liveManga.favorite)))
        val liveTrackers = liveRecord.items("tracking").sortedBy { it.number("syncId") }
        return stored.copy(
            state = liveState,
            trackers = liveTrackers,
            origins = origins,
        )
    }

    /** What the app's own backup reads from the owner now: the same releases, history, trackers and categories as the plan. */
    private suspend fun Database.compareReader(ownerId: Long, title: GraphTitle) {
        val record = recordJson(creator(listOf(manga(ownerId) ?: throw CheckFailed("the owner is gone")), BackupOptions()).single())
        val expectedChapters = (title.origins.flatMap { it.releases.map { it.chapter } } + title.recovery.flatMap { it.chapters })
        val expectedHistory = (title.origins.flatMap { o -> o.releases.mapNotNull { it.history } + o.orphanHistory } + title.recovery.flatMap { it.history })
        // Two sources can hold the same address. The order of the fields differs between both sides, so it must not decide.
        fun sorted(rows: List<JsonObject>) = JsonArray(rows.sortedBy { it.toSortedMap().toString() })
        fun orders(orders: List<Long>) = JsonArray(orders.distinct().sorted().map(::JsonPrimitive))
        val path = difference(sorted(record.items("chapters")), sorted(expectedChapters), "chapters")
            ?: difference(sorted(record.items("history")), sorted(expectedHistory), "history")
            ?: difference(sorted(record.items("tracking")), sorted(title.trackers), "tracking")
            ?: difference(orders(record.numbers("categories")), orders(categoryOrders(title)), "categories")
        if (path != null) throw CheckFailed("the app's reader does not see the plan at $path")
    }

    private fun categoryOrders(title: GraphTitle): List<Long> = title.state.numbers("categories")

    private fun JsonObject.numbers(name: String): List<Long> = this[name]?.jsonArray?.map { it.jsonPrimitive.long } ?: emptyList()

    /** Both without the variants, which live in the journal and in no row. */
    private fun bare(title: GraphTitle) = title.copy(
        origins = title.origins.map { o -> o.copy(releases = o.releases.map { it.copy(chapterVariants = emptyList(), historyVariants = emptyList()) }) },
    )

    /** The first field that differs, by its path alone: what a reader reads does not belong in a log. */
    private fun difference(a: GraphTitle, b: GraphTitle): String? =
        difference(GraphJson.encodeToJsonElement(GraphTitle.serializer(), a), GraphJson.encodeToJsonElement(GraphTitle.serializer(), b), "title")

    private fun difference(a: JsonElement?, b: JsonElement?, path: String): String? = when {
        a == b -> null
        a is JsonObject && b is JsonObject -> (a.keys + b.keys).firstNotNullOfOrNull { difference(a[it], b[it], "$path.$it") } ?: path
        a is JsonArray && b is JsonArray && a.size == b.size -> a.indices.firstNotNullOfOrNull { difference(a[it], b[it], "$path[$it]") } ?: path
        else -> path
    }

    private fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun CustomMangaInfo.isEmpty() = title == null && author == null && artist == null &&
        thumbnailUrl == null && description == null && genre == null && (status == null || status == 0L)

    private fun customInfoJson(info: CustomMangaInfo?, targetId: Long? = null): JsonObject = JsonObject(
        buildMap {
            targetId?.let { put(TARGET_ID, JsonPrimitive(it)) }
            info?.title?.let { put("customTitle", JsonPrimitive(it)) }
            info?.author?.let { put("customAuthor", JsonPrimitive(it)) }
            info?.artist?.let { put("customArtist", JsonPrimitive(it)) }
            info?.thumbnailUrl?.let { put("customThumbnailUrl", JsonPrimitive(it)) }
            info?.description?.let { put("customDescription", JsonPrimitive(it)) }
            info?.genre?.let { put("customGenre", JsonArray(it.map(::JsonPrimitive))) }
            info?.status?.takeIf { it != 0L }?.let { put("customStatus", JsonPrimitive(it)) }
        },
    )

    private fun customInfo(ownerId: Long, fields: JsonObject) = CustomMangaInfo(
        id = ownerId,
        title = fields.text("customTitle"),
        author = fields.text("customAuthor"),
        artist = fields.text("customArtist"),
        thumbnailUrl = fields.text("customThumbnailUrl"),
        description = fields.text("customDescription"),
        genre = fields.texts("customGenre").takeIf { it.isNotEmpty() || fields.field("customGenre") != null },
        status = fields.nullableLong("customStatus")?.takeIf { it != 0L },
    )

    private fun parentOnly(parentId: Long) = JsonObject(mapOf(PARENT to JsonPrimitive(parentId))).toString()

    /** A new row. Its id is new too. */
    private fun Database.insert(values: MangaRowValues, favorite: Boolean, syncing: Long): Long {
        val q = merge_storeQueries
        q.insertMangaRow(
            values.source, values.url, values.artist, values.author, values.description, values.genre, values.title, values.status,
            values.thumbnailUrl, favorite, values.lastUpdate, values.nextUpdate, values.initialized, values.viewer, values.chapterFlags,
            values.coverLastModified, values.dateAdded, values.filteredScanlators, values.updateStrategy, values.calculateInterval,
            values.lastModifiedAt, values.favoriteModifiedAt, values.version, syncing, values.notes, values.memo,
        )
        return q.lastRowId().executeAsOne()
    }

    /** The row of a title the way back brings again, with the id it had. */
    private fun Database.insertWithId(row: RawManga, syncing: Long) {
        val v = row.values
        merge_storeQueries.insertMangaRowWithId(
            row.id, v.source, v.url, v.artist, v.author, v.description, v.genre, v.title, v.status, v.thumbnailUrl, v.favorite,
            v.lastUpdate, v.nextUpdate, v.initialized, v.viewer, v.chapterFlags, v.coverLastModified, v.dateAdded,
            v.filteredScanlators, v.updateStrategy, v.calculateInterval, v.lastModifiedAt, v.favoriteModifiedAt, v.version,
            syncing, v.notes, v.memo,
        )
    }

    /** A listing's row from its header. What a backup does not hold stays as it is on a new row. */
    private fun valuesOf(m: Manga, favorite: Boolean) = MangaRowValues(
        source = m.source, url = m.url, artist = m.ogArtist, author = m.ogAuthor, description = m.ogDescription,
        genre = m.ogGenre.orEmpty(), title = m.ogTitle, status = m.ogStatus, thumbnailUrl = m.ogThumbnailUrl, favorite = favorite,
        lastUpdate = m.lastUpdate, nextUpdate = m.nextUpdate, initialized = m.initialized, viewer = m.viewerFlags,
        chapterFlags = m.chapterFlags, coverLastModified = m.coverLastModified, dateAdded = m.dateAdded,
        filteredScanlators = null, updateStrategy = m.updateStrategy, calculateInterval = 0L, lastModifiedAt = m.lastModifiedAt,
        favoriteModifiedAt = m.favoriteModifiedAt, version = m.version, isSyncing = false, notes = m.notes, memo = m.memo,
    )

    private fun Database.update(row: RawManga, syncing: Long) {
        val v = row.values
        merge_storeQueries.updateMangaRow(
            v.source, v.url, v.artist, v.author, v.description, v.genre, v.title, v.status, v.thumbnailUrl, v.favorite, v.lastUpdate,
            v.nextUpdate, v.initialized, v.viewer, v.chapterFlags, v.coverLastModified, v.dateAdded, v.filteredScanlators,
            v.updateStrategy, v.calculateInterval, v.lastModifiedAt, v.favoriteModifiedAt, v.version, syncing, v.notes, v.memo, row.id,
        )
    }

    companion object {
        const val CONVERTED = "converted"
        const val ATTACHED = "attached"
        const val OWNER = "owner"
        const val CUSTOM_INFO = "customInfo"
        const val COVER = "cover"
        const val COVER_BACK = "coverBack"
        const val PARENT = "parent"
        const val TARGET_ID = "targetId"
        const val CONVERT = "convert"
        const val REVERT = "revert"
        const val RESTORE = "restore"
        const val BACKUP = "backup"
        const val NO_PARENT = "noParent"
        const val RETIRED = "retired"
        const val NOT_ONE_TITLE = "notOneTitle"
        const val QUARANTINE = "quarantine"
        const val REVIEW = "review"
        const val NO_WRAPPER = "noWrapper"
        const val OWNER_MISSING = "ownerMissing"
        const val OWNER_HEADER = "ownerHeader"
        const val RELEASES = "releases"
        const val RECOVERY = "recovery"
    }
}
