package dev.errnolink.tsuzuki.data.merge.edit

import android.content.Context
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.Origin
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.TrackerRecord
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.LegacyState
import dev.errnolink.tsuzuki.data.merge.store.MergeFolders
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.data.merge.store.STATE_FIELDS
import dev.errnolink.tsuzuki.data.merge.store.flag
import dev.errnolink.tsuzuki.data.merge.store.items
import dev.errnolink.tsuzuki.data.merge.store.number
import dev.errnolink.tsuzuki.data.merge.store.only
import dev.errnolink.tsuzuki.data.merge.store.real
import dev.errnolink.tsuzuki.data.merge.store.recordJson
import dev.errnolink.tsuzuki.data.merge.store.recordOf
import dev.errnolink.tsuzuki.data.merge.store.text
import dev.errnolink.tsuzuki.data.merge.store.withObjectMemo
import dev.errnolink.tsuzuki.data.merge.store.without
import dev.errnolink.tsuzuki.sync.MergeEditGate
import dev.errnolink.tsuzuki.sync.MergeEditRefusal
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.sync.NekoMergeExchange
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.Merge_origin
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.MergedMangaReference
import java.util.Date

/**
 * Transactional domain operations for editing converted Neko-style merged titles (Part 5):
 * attach (including promoting an ordinary title to a converted title), detach (role = detached,
 * nothing deleted), change main source, and update info source + per-origin settings.
 *
 * Every topology edit asks [MergeEditGate.refusal], runs in a single SQLite transaction,
 * rewrites `merge_journal.title`, marks the owner row changed, and bumps the title's generation once.
 */
class MergeEdit internal constructor(
    private val handler: DatabaseHandler,
    private val creator: MangaBackupCreator,
    private val folders: FolderTokens,
    private val editGate: () -> MergeEditRefusal?,
    private val fences: MergeFences?,
) {

    constructor(
        context: Context,
        handler: DatabaseHandler,
        syncPreferences: SyncPreferences,
    ) : this(
        handler = handler,
        creator = MangaBackupCreator(),
        folders = MergeFolders.tokens,
        editGate = { MergeEditGate.refusal(syncPreferences) },
        fences = MergeFences.of(context),
    )

    suspend fun isConverted(mangaId: Long): Boolean = handler.awaitOneOrNull {
        merge_editQueries.journalByMangaId(mangaId)
    } != null

    /**
     * True when [originalId] should be handled by converted-merge attach (either already converted
     * or an ordinary non-6969 title not owned by an active legacy 6969 merge).
     */
    suspend fun shouldHandleAttach(originalId: Long): Boolean = handler.await(inTransaction = false) {
        if (merge_editQueries.journalByMangaId(originalId).executeAsOneOrNull() != null) return@await true
        val manga = mangasQueries.getMangaById(originalId).executeAsOneOrNull() ?: return@await false
        if (manga.source == MERGED_SOURCE_ID) return@await false
        merge_editQueries.activeLegacyParent(originalId).executeAsOneOrNull() == null
    }

    /** Current committed journal generation for [key], for [NekoMergeExchange.convertedGeneration]. */
    internal fun generationForKey(key: OriginKey): Long? {
        val android = handler as? AndroidDatabaseHandler
        return if (android != null) {
            android.db.merge_editQueries.journalGenerationByKey(key.source, key.url).executeAsOneOrNull()
        } else {
            runBlocking {
                handler.awaitOneOrNull { merge_editQueries.journalGenerationByKey(key.source, key.url) }
            }
        }
    }

    // ---- 1. Attach -----------------------------------------------------------------------------

    suspend fun attach(
        targetMangaId: Long,
        candidateMangaIds: List<Long>,
        stopAfterStage: Int? = null,
    ): AttachResult {
        editGate()?.let { return AttachResult.Refused(it.reason) }
        val additions = candidateMangaIds.distinct().filterNot { it == targetMangaId }
        if (additions.isEmpty()) {
            val gen = handler.awaitOneOrNull { merge_editQueries.journalByMangaId(targetMangaId) }?.generation ?: 0L
            return AttachResult.Success(targetMangaId, emptyList(), gen, changed = false)
        }
        return handler.await(inTransaction = true) {
            attachLocked(targetMangaId, additions, stopAfterStage)
        }
    }

    private suspend fun Database.attachLocked(
        targetMangaId: Long,
        additions: List<Long>,
        stopAfterStage: Int?,
    ): AttachResult {
        val sq = merge_storeQueries
        val brokenBefore = sq.foreignKeyViolations().executeAsList().size
        val eq = merge_editQueries

        val target = mangasQueries.getMangaById(targetMangaId, MangaMapper::mapManga).executeAsOneOrNull()
            ?: return AttachResult.Refused("Title no longer exists.")
        if (target.source == MERGED_SOURCE_ID) {
            return AttachResult.Refused(UPDATE_MERGED_FIRST_REASON)
        }
        val targetOwnerConflict = sq.liveOriginByKey(target.source, target.url).executeAsOneOrNull()
        if (targetOwnerConflict != null && targetOwnerConflict.manga_id != targetMangaId) {
            return AttachResult.Refused(belongsToOtherMessage(targetOwnerConflict.manga_id))
        }
        val existingJournal = eq.journalByMangaId(targetMangaId).executeAsOneOrNull()
        if (existingJournal == null && eq.activeLegacyParent(targetMangaId).executeAsOneOrNull() != null) {
            return AttachResult.Refused("This title belongs to another merged title.")
        }

        // Validate every candidate before modifying anything.
        val candidates = ArrayList<Manga>(additions.size)
        val seenKeys = HashSet<OriginKey>()
        val targetKey = OriginKey(target.source, target.url)
        seenKeys += targetKey
        for (candidateId in additions) {
            val candidate = mangasQueries.getMangaById(candidateId, MangaMapper::mapManga).executeAsOneOrNull()
                ?: return AttachResult.Refused("Selected listing no longer exists.")
            if (candidate.source == MERGED_SOURCE_ID) {
                return AttachResult.Refused(UPDATE_MERGED_FIRST_REASON)
            }
            val key = OriginKey(candidate.source, candidate.url)
            if (!seenKeys.add(key) && key != targetKey) continue

            // Refuse if candidate is a live origin of another converted title.
            val liveOrigin = sq.liveOriginByKey(candidate.source, candidate.url).executeAsOneOrNull()
            if (liveOrigin != null && liveOrigin.manga_id != targetMangaId) {
                return AttachResult.Refused(belongsToOtherMessage(liveOrigin.manga_id))
            }
            // Refuse if candidate itself is another live converted title with a journal.
            if (eq.journalByMangaId(candidateId).executeAsOneOrNull() != null &&
                eq.hasActiveOrigin(candidateId).executeAsOne()
            ) {
                return AttachResult.Refused(belongsToOtherMessage(candidateId))
            }
            // Refuse if candidate belongs to another live legacy merged title.
            val legacyParent = eq.activeLegacyParent(candidateId).executeAsOneOrNull()
            if (legacyParent != null && legacyParent != targetMangaId) {
                return AttachResult.Refused(belongsToOtherMessage(legacyParent))
            }
            // Refuse if an attached alias points to another live converted title.
            val alias = sq.alias(candidate.source, candidate.url).executeAsOneOrNull()
            if (alias != null && alias.manga_id != targetMangaId && alias.state == MergeStore.ATTACHED &&
                eq.journalByMangaId(alias.manga_id).executeAsOneOrNull() != null &&
                eq.hasActiveOrigin(alias.manga_id).executeAsOne() &&
                sq.originByKey(alias.manga_id, candidate.source, candidate.url).executeAsOneOrNull()?.role != Role.detached.name
            ) {
                return AttachResult.Refused(belongsToOtherMessage(alias.manga_id))
            }
            candidates += candidate
        }
        if (candidates.isEmpty()) {
            return AttachResult.Success(targetMangaId, emptyList(), existingJournal?.generation ?: 0L, changed = false)
        }

        val prevDbGen = existingJournal?.generation ?: 0L
        var storedTitle: GraphTitle
        var wasNewJournal = false

        // Stage 1: Promote ordinary title to a converted title if not yet converted.
        if (existingJournal == null) {
            wasNewJournal = true
            val targetRecord = recordJson(creator(listOf(target), BackupOptions()).single())
            val targetHeader = headerOf(targetRecord)
            val (sourceDir, titleDir) = folders.of(target.source, target.ogTitle)
            eq.clearOriginLegacyId(targetMangaId)
            sq.insertOrigin(
                mangaId = targetMangaId,
                source = target.source,
                url = target.url,
                role = Role.primary.name,
                title = target.ogTitle,
                legacyMangaId = targetMangaId,
                sourceDir = sourceDir,
                titleDir = titleDir,
                priority = 0L,
                update = 1L,
                download = 1L,
                lastFetch = target.lastUpdate.takeIf { it > 0L },
            )
            val primaryOriginId = sq.lastRowId().executeAsOne()

            // Attach target's existing chapters to primaryOriginId, preserving chapter ids & history.
            bindPlainChaptersToOrigin(targetMangaId, primaryOriginId)

            // Park target's existing trackers.
            val targetTrackRecords = targetRecord.items("tracking").map { rec ->
                val syncId = rec.number("syncId")
                sq.insertParkedTracker(primaryOriginId, syncId, 1L, rec.toString())
                TrackerRecord(targetKey, rec)
            }

            eq.clearAliasLegacyId(targetMangaId)
            sq.upsertAlias(target.source, target.url, targetMangaId, primaryOriginId, targetMangaId, MergeStore.ATTACHED, 1L)

            val (initialState, initialTrackers) = liveStateAndTrackers(targetMangaId)
            storedTitle = GraphTitle(
                owner = targetKey,
                state = initialState,
                infoOrigin = targetKey,
                sortMode = MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(),
                trackers = initialTrackers,
                trackerRecords = targetTrackRecords,
                origins = listOf(
                    Origin(
                        key = targetKey,
                        role = Role.primary,
                        update = true,
                        download = true,
                        priority = 0L,
                        header = targetHeader,
                    ),
                ),
                wrapper = null,
            )
        } else {
            storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), existingJournal.title)
        }
        checkStop(stopAfterStage, STAGE_PREPARE)

        // Stage 2: Attach each candidate listing.
        val attachedOriginIds = ArrayList<Long>(candidates.size)
        val updatedOriginsByKey = storedTitle.origins.associateBy { it.key }.toMutableMap()
        val trackerRecords = storedTitle.trackerRecords.toMutableList()
        val blockedTrackers = storedTitle.blockedTrackers.toMutableSet()
        var ownerFavorite = target.favorite
        var ownerDateAdded = target.dateAdded

        for (candidate in candidates) {
            val candKey = OriginKey(candidate.source, candidate.url)
            val candRecord = recordJson(creator(listOf(candidate), BackupOptions()).single())
            val candHeader = headerOf(candRecord)
            val (candSourceDir, candTitleDir) = folders.of(candidate.source, candidate.ogTitle)

            val existingOrigins = sq.originsOf(targetMangaId).executeAsList()
            val nextPriority = (existingOrigins.filter { it.role != Role.detached.name }.maxOfOrNull { it.priority } ?: -1L) + 1L
            val existingOrigin = existingOrigins.firstOrNull { it.source == candidate.source && it.url == candidate.url }

            val originId: Long
            val originPriority: Long
            val originUpdate: Boolean
            val originDownload: Boolean
            val finalRole: Role

            if (existingOrigin != null) {
                originId = existingOrigin._id
                val wasPrimary = existingOrigin.role == Role.primary.name
                finalRole = if (wasPrimary) Role.primary else Role.attached
                originPriority = if (existingOrigin.role == Role.detached.name) nextPriority else existingOrigin.priority
                originUpdate = existingOrigin.update == 1L
                originDownload = existingOrigin.download == 1L
                eq.clearOriginLegacyId(candidate.id)
                val keptSourceDir = existingOrigin.source_dir?.takeIf { it.isNotBlank() } ?: candSourceDir
                val keptTitleDir = existingOrigin.title_dir?.takeIf { it.isNotBlank() } ?: candTitleDir
                val keptTitle = candidate.ogTitle.takeIf { it.isNotBlank() } ?: existingOrigin.title
                eq.updateOriginForReattach(
                    role = finalRole.name,
                    title = keptTitle,
                    legacyMangaId = candidate.id,
                    sourceDir = keptSourceDir,
                    titleDir = keptTitleDir,
                    priority = originPriority,
                    originId = originId,
                )
            } else {
                finalRole = Role.attached
                originPriority = nextPriority
                originUpdate = true
                originDownload = true
                eq.clearOriginLegacyId(candidate.id)
                sq.insertOrigin(
                    mangaId = targetMangaId,
                    source = candidate.source,
                    url = candidate.url,
                    role = finalRole.name,
                    title = candidate.ogTitle,
                    legacyMangaId = candidate.id,
                    sourceDir = candSourceDir,
                    titleDir = candTitleDir,
                    priority = originPriority,
                    update = 1L,
                    download = 1L,
                    lastFetch = candidate.lastUpdate.takeIf { it > 0L },
                )
                originId = sq.lastRowId().executeAsOne()
            }
            attachedOriginIds += originId

            // Move chapters (preserving _id, read, last_page_read, bookmark, history, page_totals).
            moveCandidateChapters(candidate.id, targetMangaId, originId)
            checkStop(stopAfterStage, STAGE_CHAPTERS)

            // Union categories onto owner.
            val candCategories = sq.categoryLinksOf(listOf(candidate.id)) { _, catId -> catId }.executeAsList()
            for (catId in candCategories) {
                if (!eq.hasCategoryLink(targetMangaId, catId).executeAsOne()) {
                    sq.insertCategoryLink(targetMangaId, catId)
                }
            }

            // Merge/park trackers onto owner.
            mergeCandidateTrackers(
                ownerId = targetMangaId,
                candidateId = candidate.id,
                originId = originId,
                candidateKey = candKey,
                candidateTrackJson = candRecord.items("tracking"),
                trackerRecords = trackerRecords,
                blockedTrackers = blockedTrackers,
            )

            // Merge library membership & dateAdded (F1/F2): attaching makes/keeps owner in library.
            if (!ownerFavorite) {
                ownerFavorite = true
                if (ownerDateAdded <= 0L) {
                    ownerDateAdded = candidate.dateAdded.takeIf { it > 0L } ?: System.currentTimeMillis()
                }
            } else if (ownerDateAdded <= 0L && candidate.dateAdded > 0L) {
                ownerDateAdded = candidate.dateAdded
            }

            // Alias & remove candidate as an entry of its own.
            eq.clearAliasLegacyId(candidate.id)
            sq.upsertAlias(candidate.source, candidate.url, targetMangaId, originId, candidate.id, MergeStore.ATTACHED, prevDbGen.coerceAtLeast(1L))
            sq.deleteMangaRows(listOf(candidate.id))

            val prevOrigin = updatedOriginsByKey[candKey]
            updatedOriginsByKey[candKey] = (prevOrigin ?: Origin(key = candKey)).copy(
                role = finalRole,
                update = originUpdate,
                download = originDownload,
                priority = originPriority,
                header = candHeader,
            )
        }
        checkStop(stopAfterStage, STAGE_MEMBERSHIP)

        // Ensure owner favorite & dateAdded updated if needed.
        if (ownerFavorite != target.favorite || ownerDateAdded != target.dateAdded) {
            eq.updateOwnerMembership(ownerFavorite, ownerDateAdded, targetMangaId)
        }
        eq.markOwnerChanged(targetMangaId)

        // Rebuild stored GraphTitle.
        val (liveState, liveTrackers) = liveStateAndTrackers(targetMangaId)
        val sortedOrigins = updatedOriginsByKey.values.sortedWith(
            compareBy<Origin>({ it.role != Role.primary }, { it.priority }, { it.key }),
        )
        val updatedTitle = storedTitle.copy(
            state = liveState,
            trackers = liveTrackers,
            trackerRecords = trackerRecords,
            blockedTrackers = blockedTrackers.sorted(),
            origins = sortedOrigins,
        )
        val encodedTitle = GraphJson.encodeToString(GraphTitle.serializer(), updatedTitle)

        if (sq.foreignKeyViolations().executeAsList().size > brokenBefore) {
            throw IllegalStateException("Foreign key violation after attach")
        }

        // Write journal title before final stop check so rollback of journal writes is testable too.
        val now = System.currentTimeMillis()
        if (wasNewJournal) {
            val emptyLegacy = LegacyState(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), JsonArray(emptyList()))
            sq.insertJournal(
                mangaId = targetMangaId,
                state = MergeStore.CONVERTED,
                stage = MergeStoreSwitch.RETIRE.toLong(),
                generation = prevDbGen,
                planVersion = MergeStoreSwitch.PLAN_VERSION.toLong(),
                legacy = emptyLegacy.asJson.toString(),
                title = encodedTitle,
                createdAt = now,
            )
        } else {
            eq.updateJournalTitleOnly(encodedTitle, targetMangaId)
        }
        checkStop(stopAfterStage, STAGE_JOURNAL)

        // Bump generation ONCE (only reached if all DB work & checks succeeded).
        val ownerKey = updatedTitle.owner
        val nextGen = bumpGeneration(ownerKey, prevDbGen)
        eq.updateJournalGeneration(nextGen, targetMangaId)
        eq.updateAliasGenerationForOwner(nextGen, targetMangaId)

        return AttachResult.Success(targetMangaId, attachedOriginIds, nextGen, changed = true)
    }

    // ---- 2. Detach -----------------------------------------------------------------------------

    suspend fun detach(
        ownerId: Long,
        originId: Long,
        stopAfterStage: Int? = null,
    ): DetachResult {
        editGate()?.let { return DetachResult.Refused(it.reason) }
        return handler.await(inTransaction = true) {
            detachLocked(ownerId, originId, stopAfterStage)
        }
    }

    private suspend fun Database.detachLocked(
        ownerId: Long,
        originId: Long,
        stopAfterStage: Int?,
    ): DetachResult {
        val sq = merge_storeQueries
        val brokenBefore = sq.foreignKeyViolations().executeAsList().size
        val eq = merge_editQueries

        val journal = eq.journalByMangaId(ownerId).executeAsOneOrNull()
            ?: return DetachResult.Refused("Title is not a converted merged title.")
        if (mangasQueries.getMangaById(ownerId).executeAsOneOrNull() == null) {
            return DetachResult.Refused("Title no longer exists.")
        }
        val allOrigins = sq.originsOf(ownerId).executeAsList()
        val targetOrigin = allOrigins.firstOrNull { it._id == originId }
            ?: return DetachResult.Refused("Source origin not found.")

        if (targetOrigin.role == Role.detached.name) {
            val existingDetached = eq.mangaIdByKeyExcluding(targetOrigin.source, targetOrigin.url, ownerId).executeAsOneOrNull()
                ?: targetOrigin.legacy_manga_id
                ?: -1L
            val activeCount = allOrigins.count { it.role != Role.detached.name }
            return DetachResult.Success(ownerId, existingDetached, activeCount, journal.generation, changed = false)
        }

        val activeOrigins = allOrigins.filter { it.role != Role.detached.name }
        val remainingActive = activeOrigins.filter { it._id != originId }
        if (remainingActive.isEmpty()) {
            return DetachResult.Refused("Cannot remove the only remaining source.")
        }

        val storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), journal.title)
        val oldOwnerKey = storedTitle.owner
        val targetKey = OriginKey(targetOrigin.source, targetOrigin.url)
        val prevDbGen = journal.generation

        // If detaching the current primary origin, promote the highest-priority remaining active origin first.
        val promotedPrimary: Merge_origin? = if (targetOrigin.role == Role.primary.name) {
            val inOrder = remainingActive.sortedWith(compareBy<Merge_origin>({ it.priority }, { OriginKey(it.source, it.url) }))
            inOrder.firstOrNull { twinInUse(ownerId, it) == null }
                ?: return DetachResult.Refused(belongsToOtherMessage(twinInUse(ownerId, inOrder.first())!!))
        } else {
            null
        }
        val newOwnerKey = promotedPrimary?.let { OriginKey(it.source, it.url) } ?: oldOwnerKey

        val trackerRecords = storedTitle.trackerRecords.toMutableList()
        val blockedTrackers = storedTitle.blockedTrackers.toMutableSet()

        // Stage 1: Mark origin detached (never delete it) and promote new primary if needed.
        eq.updateOriginRole(Role.detached.name, targetOrigin._id)
        if (promotedPrimary != null) {
            eq.updateOriginRole(Role.primary.name, promotedPrimary._id)
            takeInTwins(ownerId, promotedPrimary, trackerRecords, blockedTrackers)
            eq.updateOwnerKey(promotedPrimary.source, promotedPrimary.url, ownerId)
        }
        checkStop(stopAfterStage, STAGE_PREPARE)

        // Stage 2: Create or reuse an ordinary mangas row for the detached listing.
        val storedTargetOrigin = storedTitle.origins.firstOrNull { it.key == targetKey }
        val detachedMangaId = restoreOrdinaryMangaRow(ownerId, targetOrigin, storedTargetOrigin?.header)
        eq.clearOriginLegacyId(detachedMangaId)
        eq.updateOriginRoleAndLegacyId(Role.detached.name, detachedMangaId, targetOrigin._id)

        // Stage 3: Move all chapters of this origin to the ordinary manga row (origin_id = NULL, _id preserved!).
        moveOriginChaptersToPlainManga(ownerId, targetOrigin._id, detachedMangaId)
        checkStop(stopAfterStage, STAGE_CHAPTERS)

        // Stage 4: Update infoOrigin if it pointed at the detached origin, update aliases & owner sync stamp.
        val newInfoOrigin = if (storedTitle.infoOrigin == targetKey) {
            newOwnerKey
        } else {
            storedTitle.infoOrigin
        }
        if (storedTitle.infoOrigin == targetKey) {
            val infoHeader = storedTitle.origins.firstOrNull { it.key == newInfoOrigin }?.header
            applyInfoFromHeaderIfPresent(ownerId, infoHeader)
        }
        eq.clearAliasLegacyId(detachedMangaId)
        sq.upsertAlias(
            source = targetOrigin.source,
            url = targetOrigin.url,
            mangaId = ownerId,
            originId = targetOrigin._id,
            legacyMangaId = detachedMangaId,
            state = Role.detached.name,
            generation = prevDbGen,
        )
        eq.markOwnerChanged(ownerId)
        checkStop(stopAfterStage, STAGE_MEMBERSHIP)

        // Rebuild stored GraphTitle.
        val (liveState, liveTrackers) = liveStateAndTrackers(ownerId)
        val updatedOrigins = storedTitle.origins.map { origin ->
            when {
                origin.key == targetKey -> origin.copy(role = Role.detached)
                promotedPrimary != null && origin.key == newOwnerKey -> origin.copy(role = Role.primary)
                else -> origin
            }
        }.let { list ->
            if (list.any { it.key == targetKey }) {
                list
            } else {
                list + Origin(
                    key = targetKey,
                    role = Role.detached,
                    update = targetOrigin.update == 1L,
                    download = targetOrigin.download == 1L,
                    priority = targetOrigin.priority,
                )
            }
        }.sortedWith(compareBy<Origin>({ it.role != Role.primary }, { it.priority }, { it.key }))

        val updatedTitle = storedTitle.copy(
            owner = newOwnerKey,
            infoOrigin = newInfoOrigin,
            state = liveState,
            trackers = liveTrackers,
            trackerRecords = trackerRecords,
            blockedTrackers = blockedTrackers.sorted(),
            origins = updatedOrigins,
        )
        val encodedTitle = GraphJson.encodeToString(GraphTitle.serializer(), updatedTitle)

        if (sq.foreignKeyViolations().executeAsList().size > brokenBefore) {
            throw IllegalStateException("Foreign key violation after detach")
        }

        eq.updateJournalTitleOnly(encodedTitle, ownerId)
        checkStop(stopAfterStage, STAGE_JOURNAL)

        val nextGen = bumpGeneration(newOwnerKey, prevDbGen, oldOwnerKey.takeIf { it != newOwnerKey })
        eq.updateJournalGeneration(nextGen, ownerId)
        eq.updateAliasGenerationForOwner(nextGen, ownerId)

        return DetachResult.Success(
            ownerId = ownerId,
            detachedMangaId = detachedMangaId,
            activeCount = remainingActive.size,
            generation = nextGen,
            changed = true,
        )
    }

    // ---- 3. Change Main Source -----------------------------------------------------------------

    suspend fun changeMainSource(
        ownerId: Long,
        newPrimaryOriginId: Long,
        stopAfterStage: Int? = null,
    ): ChangeMainSourceResult {
        editGate()?.let { return ChangeMainSourceResult.Refused(it.reason) }
        return handler.await(inTransaction = true) {
            changeMainSourceLocked(ownerId, newPrimaryOriginId, stopAfterStage)
        }
    }

    private suspend fun Database.changeMainSourceLocked(
        ownerId: Long,
        newPrimaryOriginId: Long,
        stopAfterStage: Int?,
    ): ChangeMainSourceResult {
        val sq = merge_storeQueries
        val brokenBefore = sq.foreignKeyViolations().executeAsList().size
        val eq = merge_editQueries

        val journal = eq.journalByMangaId(ownerId).executeAsOneOrNull()
            ?: return ChangeMainSourceResult.Refused("Title is not a converted merged title.")
        val allOrigins = sq.originsOf(ownerId).executeAsList()
        val target = allOrigins.firstOrNull { it._id == newPrimaryOriginId }
            ?: return ChangeMainSourceResult.Refused("Selected source origin not found.")
        if (target.role == Role.detached.name) {
            return ChangeMainSourceResult.Refused("Cannot set a detached source as the main source.")
        }
        val currentPrimary = allOrigins.firstOrNull { it.role == Role.primary.name }
        if (currentPrimary != null && currentPrimary._id == target._id) {
            return ChangeMainSourceResult.Success(ownerId, target._id, journal.generation, changed = false)
        }

        twinInUse(ownerId, target)?.let { return ChangeMainSourceResult.Refused(belongsToOtherMessage(it)) }

        val storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), journal.title)
        val oldOwnerKey = storedTitle.owner
        val newOwnerKey = OriginKey(target.source, target.url)
        val prevDbGen = journal.generation

        val trackerRecords = storedTitle.trackerRecords.toMutableList()
        val blockedTrackers = storedTitle.blockedTrackers.toMutableSet()

        // Swap primary role safely respecting merge_origin_primary unique index.
        eq.demotePrimaryOrigin(ownerId)
        eq.updateOriginRole(Role.primary.name, target._id)
        checkStop(stopAfterStage, STAGE_PREPARE)

        // Update owner row's (source, url) to the new primary origin.
        takeInTwins(ownerId, target, trackerRecords, blockedTrackers)
        eq.updateOwnerKey(target.source, target.url, ownerId)
        eq.markOwnerChanged(ownerId)
        checkStop(stopAfterStage, STAGE_MEMBERSHIP)

        // Rewrite journal title with new owner and reordered origins (primary first).
        val (liveState, liveTrackers) = liveStateAndTrackers(ownerId)
        val updatedOrigins = storedTitle.origins.map { origin ->
            when {
                origin.key == newOwnerKey -> origin.copy(role = Role.primary)
                origin.role == Role.primary -> origin.copy(role = Role.attached)
                else -> origin
            }
        }.sortedWith(compareBy<Origin>({ it.role != Role.primary }, { it.priority }, { it.key }))

        val updatedTitle = storedTitle.copy(
            owner = newOwnerKey,
            state = liveState,
            trackers = liveTrackers,
            trackerRecords = trackerRecords,
            blockedTrackers = blockedTrackers.sorted(),
            origins = updatedOrigins,
        )
        val encodedTitle = GraphJson.encodeToString(GraphTitle.serializer(), updatedTitle)

        if (sq.foreignKeyViolations().executeAsList().size > brokenBefore) {
            throw IllegalStateException("Foreign key violation after changeMainSource")
        }

        eq.updateJournalTitleOnly(encodedTitle, ownerId)
        checkStop(stopAfterStage, STAGE_JOURNAL)

        val nextGen = bumpGeneration(newOwnerKey, prevDbGen, oldOwnerKey)
        eq.updateJournalGeneration(nextGen, ownerId)
        eq.updateAliasGenerationForOwner(nextGen, ownerId)

        return ChangeMainSourceResult.Success(ownerId, target._id, nextGen, changed = true)
    }

    // ---- 4. Update Settings (info source, sortMode, per-origin update/download/priority/order) -

    suspend fun updateSettings(
        ownerId: Long,
        sortMode: Int,
        infoOriginId: Long?,
        originSettings: List<OriginSettingUpdate>,
        stopAfterStage: Int? = null,
    ): UpdateSettingsResult = handler.await(inTransaction = true) {
        updateSettingsLocked(ownerId, sortMode, infoOriginId, originSettings, stopAfterStage)
    }

    private suspend fun Database.updateSettingsLocked(
        ownerId: Long,
        sortMode: Int,
        infoOriginId: Long?,
        originSettings: List<OriginSettingUpdate>,
        stopAfterStage: Int?,
    ): UpdateSettingsResult {
        val sq = merge_storeQueries
        val brokenBefore = sq.foreignKeyViolations().executeAsList().size
        val eq = merge_editQueries

        val journal = eq.journalByMangaId(ownerId).executeAsOneOrNull()
            ?: return UpdateSettingsResult.Refused("Title is not a converted merged title.")
        val allOrigins = sq.originsOf(ownerId).executeAsList()
        val activeById = allOrigins.filter { it.role != Role.detached.name }.associateBy { it._id }

        val infoOriginRow = if (infoOriginId != null) {
            activeById[infoOriginId]
                ?: return UpdateSettingsResult.Refused("Selected info source is not active on this title.")
        } else {
            null
        }

        for (setting in originSettings) {
            if (setting.originId !in activeById) {
                return UpdateSettingsResult.Refused("Origin ${setting.originId} is not active on this title.")
            }
        }
        checkStop(stopAfterStage, STAGE_PREPARE)

        // Apply per-origin updates in DB.
        for (setting in originSettings) {
            eq.updateOriginSettings(
                priority = setting.priority.toLong(),
                update = if (setting.update) 1L else 0L,
                download = if (setting.download) 1L else 0L,
                originId = setting.originId,
                mangaId = ownerId,
            )
        }
        checkStop(stopAfterStage, STAGE_MEMBERSHIP)

        val storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), journal.title)
        val newInfoOriginKey = infoOriginRow?.let { OriginKey(it.source, it.url) } ?: storedTitle.infoOrigin
        if (newInfoOriginKey != storedTitle.infoOrigin) {
            val infoHeader = storedTitle.origins.firstOrNull { it.key == newInfoOriginKey }?.header
            applyInfoFromHeaderIfPresent(ownerId, infoHeader)
        }

        val updatesByKey = originSettings.associate { setting ->
            val row = activeById.getValue(setting.originId)
            OriginKey(row.source, row.url) to setting
        }
        val updatedOrigins = storedTitle.origins.map { origin ->
            val setting = updatesByKey[origin.key]
            if (setting != null) {
                origin.copy(
                    priority = setting.priority.toLong(),
                    update = setting.update,
                    download = setting.download,
                )
            } else {
                origin
            }
        }.sortedWith(compareBy<Origin>({ it.role != Role.primary }, { it.priority }, { it.key }))

        eq.markOwnerChanged(ownerId)
        val (liveState, liveTrackers) = liveStateAndTrackers(ownerId)
        val updatedTitle = storedTitle.copy(
            infoOrigin = newInfoOriginKey,
            sortMode = sortMode.toLong(),
            state = liveState,
            trackers = liveTrackers,
            origins = updatedOrigins,
        )
        val encodedTitle = GraphJson.encodeToString(GraphTitle.serializer(), updatedTitle)

        if (sq.foreignKeyViolations().executeAsList().size > brokenBefore) {
            throw IllegalStateException("Foreign key violation after updateSettings")
        }

        // Settings do NOT change topology, so generation stays unchanged (EXCHANGE.md section 4).
        eq.updateJournalTitleOnly(encodedTitle, ownerId)
        checkStop(stopAfterStage, STAGE_JOURNAL)

        return UpdateSettingsResult.Success(ownerId = ownerId, changed = true)
    }

    // ---- 5. Retire after migration replace -----------------------------------------------------

    /**
     * Marks every active origin of [ownerId] detached after migrating with `replace = true`, so no
     * origin key remains permanently locked in `merge_origin_live_key`.
     */
    suspend fun retireForMigration(ownerId: Long) {
        handler.await(inTransaction = true) {
            val eq = merge_editQueries
            val journal = eq.journalByMangaId(ownerId).executeAsOneOrNull() ?: return@await
            if (!eq.hasActiveOrigin(ownerId).executeAsOne()) return@await

            val storedTitle = GraphJson.decodeFromString(GraphTitle.serializer(), journal.title)
            val prevDbGen = journal.generation

            eq.detachAllOriginsOfOwner(ownerId)
            eq.detachAllAliasesOfOwner(ownerId)
            eq.markOwnerChanged(ownerId)

            val (liveState, liveTrackers) = liveStateAndTrackers(ownerId)
            val updatedTitle = storedTitle.copy(
                state = JsonObject(liveState + ("favorite" to JsonPrimitive(false))),
                trackers = liveTrackers,
                origins = storedTitle.origins.map { it.copy(role = Role.detached) },
            )
            val nextGen = bumpGeneration(storedTitle.owner, prevDbGen)
            eq.updateJournal(
                generation = nextGen,
                title = GraphJson.encodeToString(GraphTitle.serializer(), updatedTitle),
                mangaId = ownerId,
            )
            eq.updateAliasGenerationForOwner(nextGen, ownerId)
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun Database.belongsToOtherMessage(otherMangaId: Long): String {
        val otherTitle = merge_editQueries.mangaTitleById(otherMangaId).executeAsOneOrNull()?.takeIf { it.isNotBlank() }
        return if (otherTitle != null) {
            "This listing already belongs to \"$otherTitle\"."
        } else {
            "This listing already belongs to another live title."
        }
    }

    /** Another row with the address of [origin] that is a live title of its own or belongs to any legacy merge. */
    private fun Database.twinInUse(ownerId: Long, origin: Merge_origin): Long? {
        val eq = merge_editQueries
        val twins = eq.mangaIdsByKeyExcluding(origin.source, origin.url, ownerId).executeAsList()
        for (twin in twins) {
            val row = mangasQueries.getMangaById(twin).executeAsOneOrNull() ?: continue
            val hasLiveJournal = eq.journalByMangaId(twin).executeAsOneOrNull() != null &&
                eq.hasActiveOrigin(twin).executeAsOne()
            val inUse = row.favorite ||
                hasLiveJournal ||
                eq.anyLegacyParent(twin).executeAsOneOrNull() != null
            if (inUse) return twin
        }
        return null
    }

    /**
     * Opening a listing in Browse makes a row of its own. Before the title takes that address, what was read or
     * configured there goes to the title and the row goes, or the address would lead to two titles.
     */
    private suspend fun Database.takeInTwins(
        ownerId: Long,
        origin: Merge_origin,
        trackerRecords: MutableList<TrackerRecord>,
        blockedTrackers: MutableSet<Long>,
    ) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val originKey = OriginKey(origin.source, origin.url)
        val twins = eq.mangaIdsByKeyExcluding(origin.source, origin.url, ownerId).executeAsList()
        for (twin in twins) {
            val row = mangasQueries.getMangaById(twin, MangaMapper::mapManga).executeAsOneOrNull() ?: continue
            val hasLiveJournal = eq.journalByMangaId(twin).executeAsOneOrNull() != null &&
                eq.hasActiveOrigin(twin).executeAsOne()
            if (row.favorite || hasLiveJournal || eq.anyLegacyParent(twin).executeAsOneOrNull() != null) {
                continue
            }
            moveCandidateChapters(twin, ownerId, origin._id)
            val twinCategories = sq.categoryLinksOf(listOf(twin)) { _, catId -> catId }.executeAsList()
            for (catId in twinCategories) {
                if (!eq.hasCategoryLink(ownerId, catId).executeAsOne()) {
                    sq.insertCategoryLink(ownerId, catId)
                }
            }
            val twinScanlators = excluded_scanlatorsQueries.getExcludedScanlatorsByMangaId(twin).executeAsList()
            for (scanlator in twinScanlators) {
                if (!eq.hasExcludedScanlator(ownerId, scanlator).executeAsOne()) {
                    excluded_scanlatorsQueries.insert(ownerId, scanlator)
                }
            }
            if (sq.tracksWithIdOf(twin).executeAsList().isNotEmpty()) {
                val twinRecord = recordJson(creator(listOf(row), BackupOptions()).single())
                mergeCandidateTrackers(
                    ownerId = ownerId,
                    candidateId = twin,
                    originId = origin._id,
                    candidateKey = originKey,
                    candidateTrackJson = twinRecord.items("tracking"),
                    trackerRecords = trackerRecords,
                    blockedTrackers = blockedTrackers,
                )
            }
            eq.clearOriginLegacyId(twin)
            eq.clearAliasLegacyId(twin)
            sq.deleteMangaRows(listOf(twin))
        }
    }

    private fun Database.bindPlainChaptersToOrigin(ownerId: Long, primaryOriginId: Long) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val chapters = eq.chaptersOfMangaFull(ownerId).executeAsList()
        val seenByUrl = HashMap<String, Long>()
        for (ch in chapters) {
            val prevId = seenByUrl[ch.url]
            if (prevId == null) {
                sq.setChapterSyncing(1L, ch._id)
                sq.moveChapter(ownerId, primaryOriginId, ch._id)
                sq.setChapterSyncing(ch.is_syncing, ch._id)
                seenByUrl[ch.url] = ch._id
            } else {
                foldDuplicateChapter(prevId, ch._id, ownerId, primaryOriginId)
            }
        }
    }

    private fun Database.moveCandidateChapters(candidateId: Long, ownerId: Long, originId: Long) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val candidateChapters = eq.chaptersOfMangaFull(candidateId).executeAsList()
        for (ch in candidateChapters) {
            val existing = sq.chapterByOrigin(originId, ch.url).executeAsOneOrNull()
            if (existing == null) {
                sq.setChapterSyncing(1L, ch._id)
                sq.moveChapter(ownerId, originId, ch._id)
                sq.setChapterSyncing(ch.is_syncing, ch._id)
            } else {
                foldDuplicateChapter(existing._id, ch._id, ownerId, originId)
            }
        }
    }

    private fun Database.moveOriginChaptersToPlainManga(ownerId: Long, originId: Long, detachedMangaId: Long) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val chapters = eq.chaptersByOrigin(ownerId, originId).executeAsList()
        for (ch in chapters) {
            val existing = eq.chapterByMangaAndUrl(detachedMangaId, ch.url).executeAsOneOrNull()
            if (existing == null) {
                sq.setChapterSyncing(1L, ch._id)
                sq.moveChapter(detachedMangaId, null, ch._id)
                sq.setChapterSyncing(ch.is_syncing, ch._id)
            } else {
                foldDuplicateChapter(existing._id, ch._id, detachedMangaId, null)
            }
        }
    }

    /** Folds reading progress (R5/R6) from [losingId] into [keptId], then deletes [losingId]. */
    private fun Database.foldDuplicateChapter(keptId: Long, losingId: Long, targetMangaId: Long, targetOriginId: Long?) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val kept = chaptersQueries.getChapterById(keptId).executeAsOne()
        val losing = chaptersQueries.getChapterById(losingId).executeAsOne()

        val losingFurther = (if (losing.read) 1 else 0) > (if (kept.read) 1 else 0) ||
            (losing.read == kept.read && losing.last_page_read > kept.last_page_read)
        val mergedRead = kept.read || losing.read
        val mergedBookmark = kept.bookmark || losing.bookmark
        val mergedLastPage = if (losingFurther) losing.last_page_read else kept.last_page_read
        val cleanedMemo = if (MergeOrigin.REMOVED_MEMO_KEY in kept.memo) {
            JsonObject(kept.memo - MergeOrigin.REMOVED_MEMO_KEY)
        } else {
            kept.memo
        }

        sq.setChapterSyncing(1L, keptId)
        sq.updateChapterRow(
            mangaId = targetMangaId,
            originId = targetOriginId,
            name = kept.name,
            scanlator = kept.scanlator,
            read = mergedRead,
            bookmark = mergedBookmark,
            lastPageRead = mergedLastPage,
            chapterNumber = kept.chapter_number,
            sourceOrder = kept.source_order,
            dateFetch = maxOf(kept.date_fetch, losing.date_fetch),
            dateUpload = maxOf(kept.date_upload, losing.date_upload),
            lastModifiedAt = maxOf(kept.last_modified_at, losing.last_modified_at),
            version = maxOf(kept.version, losing.version),
            memo = cleanedMemo,
            id = keptId,
        )
        sq.setChapterSyncing(kept.is_syncing, keptId)

        sq.historyOfChapters(listOf(losingId)).executeAsList().forEach { h ->
            if ((h.last_read ?: 0L) != 0L || h.time_read != 0L) {
                sq.upsertHistoryMax(keptId, h.last_read?.let(::Date), h.time_read)
            }
        }
        eq.deleteChapterById(losingId)
    }

    private fun Database.mergeCandidateTrackers(
        ownerId: Long,
        candidateId: Long,
        originId: Long,
        candidateKey: OriginKey,
        candidateTrackJson: List<JsonObject>,
        trackerRecords: MutableList<TrackerRecord>,
        blockedTrackers: MutableSet<Long>,
    ) {
        val sq = merge_storeQueries
        val eq = merge_editQueries
        val ownerTracksBySync = sq.tracksWithIdOf(ownerId).executeAsList().associateBy { it.sync_id }.toMutableMap()
        val candidateTracks = sq.tracksWithIdOf(candidateId).executeAsList()
        val existingParked = sq.parkedTrackersOf(ownerId).executeAsList()
            .map { Triple(it.origin_id, it.sync_id, it.record) }
            .toHashSet()
        val jsonBySync = candidateTrackJson.groupBy { it.number("syncId") }

        for (track in candidateTracks) {
            val recJson = jsonBySync[track.sync_id]?.firstOrNull()
            val existingOwner = ownerTracksBySync[track.sync_id]
            val activeFlag: Long
            if (existingOwner == null) {
                eq.moveTrackToOwner(ownerId, track._id)
                ownerTracksBySync[track.sync_id] = track
                activeFlag = 1L
            } else {
                activeFlag = 0L
                val sameTarget = (existingOwner.remote_id != 0L && track.remote_id != 0L && existingOwner.remote_id == track.remote_id) ||
                    (existingOwner.remote_id == 0L || track.remote_id == 0L) &&
                    existingOwner.remote_url.isNotEmpty() && existingOwner.remote_url == track.remote_url
                if (sameTarget) {
                    val conflictingFields =
                        existingOwner.status != track.status ||
                            (existingOwner.score != 0.0 && track.score != 0.0 && existingOwner.score != track.score) ||
                            (existingOwner.start_date != 0L && track.start_date != 0L && existingOwner.start_date != track.start_date) ||
                            (existingOwner.finish_date != 0L && track.finish_date != 0L && existingOwner.finish_date != track.finish_date) ||
                            ((existingOwner.library_id ?: 0L) != 0L && (track.library_id ?: 0L) != 0L && existingOwner.library_id != track.library_id)
                    if (conflictingFields) {
                        blockedTrackers += track.sync_id
                    }
                    sq.updateTrackRow(
                        remoteId = if (existingOwner.remote_id != 0L) existingOwner.remote_id else track.remote_id,
                        libraryId = existingOwner.library_id?.takeIf { it != 0L } ?: track.library_id,
                        title = existingOwner.title.ifEmpty { track.title },
                        lastChapterRead = maxOf(existingOwner.last_chapter_read, track.last_chapter_read),
                        totalChapters = maxOf(existingOwner.total_chapters, track.total_chapters),
                        status = existingOwner.status,
                        score = if (existingOwner.score != 0.0) existingOwner.score else track.score,
                        remoteUrl = existingOwner.remote_url.ifEmpty { track.remote_url },
                        startDate = if (existingOwner.start_date != 0L) existingOwner.start_date else track.start_date,
                        finishDate = if (existingOwner.finish_date != 0L) existingOwner.finish_date else track.finish_date,
                        private = existingOwner.is_private || track.is_private,
                        id = existingOwner._id,
                    )
                } else {
                    blockedTrackers += track.sync_id
                }
            }
            if (recJson != null) {
                val recordText = recJson.toString()
                if (Triple(originId, track.sync_id, recordText) !in existingParked) {
                    sq.insertParkedTracker(originId, track.sync_id, activeFlag, recordText)
                    existingParked += Triple(originId, track.sync_id, recordText)
                }
                val entry = TrackerRecord(candidateKey, recJson)
                if (entry !in trackerRecords) trackerRecords += entry
            }
        }
    }

    private fun Database.restoreOrdinaryMangaRow(
        ownerId: Long,
        origin: Merge_origin,
        header: JsonObject?,
    ): Long {
        val sq = merge_storeQueries
        val eq = merge_editQueries

        // Reuse any existing ordinary mangas row for this (source, url) that isn't the owner.
        eq.mangaIdByKeyExcluding(origin.source, origin.url, ownerId).executeAsOneOrNull()?.let { return it }

        val restored = header?.let { h ->
            val cleaned = stripManifestFromHeader(h)
            runCatching { recordOf(cleaned.withObjectMemo()).getMangaImpl() }.getOrNull()
        }
        val title = restored?.ogTitle?.takeIf { it.isNotBlank() } ?: origin.title?.takeIf { it.isNotBlank() } ?: origin.url
        val genre = restored?.ogGenre.orEmpty()
        val status = restored?.ogStatus ?: 0L
        val initialized = restored?.initialized ?: false
        val viewer = restored?.viewerFlags ?: 0L
        val chapterFlags = restored?.chapterFlags ?: 0L
        val dateAdded = restored?.dateAdded ?: 0L
        val updateStrategy = restored?.updateStrategy ?: UpdateStrategy.ALWAYS_UPDATE
        val lastModifiedAt = restored?.lastModifiedAt ?: 0L
        val favoriteModifiedAt = restored?.favoriteModifiedAt
        val version = restored?.version ?: 0L
        val notes = restored?.notes.orEmpty()
        val memo = restored?.memo ?: JsonObject(emptyMap())

        // Reuse legacy_manga_id if free, otherwise allocate a new row id.
        val legacyId = origin.legacy_manga_id
        val canReuseLegacyId = legacyId != null && legacyId != ownerId &&
            mangasQueries.getMangaById(legacyId).executeAsOneOrNull() == null
        if (canReuseLegacyId) {
            sq.insertMangaRowWithId(
                id = legacyId!!,
                source = origin.source,
                url = origin.url,
                artist = restored?.ogArtist,
                author = restored?.ogAuthor,
                description = restored?.ogDescription,
                genre = genre,
                title = title,
                status = status,
                thumbnailUrl = restored?.ogThumbnailUrl,
                favorite = false,
                lastUpdate = origin.last_fetch ?: 0L,
                nextUpdate = 0L,
                initialized = initialized,
                viewer = viewer,
                chapterFlags = chapterFlags,
                coverLastModified = 0L,
                dateAdded = dateAdded,
                filteredScanlators = null,
                updateStrategy = updateStrategy,
                calculateInterval = 0L,
                lastModifiedAt = lastModifiedAt,
                favoriteModifiedAt = favoriteModifiedAt,
                version = version,
                isSyncing = 0L,
                notes = notes,
                memo = memo,
            )
            return legacyId
        }

        sq.insertMangaRow(
            source = origin.source,
            url = origin.url,
            artist = restored?.ogArtist,
            author = restored?.ogAuthor,
            description = restored?.ogDescription,
            genre = genre,
            title = title,
            status = status,
            thumbnailUrl = restored?.ogThumbnailUrl,
            favorite = false,
            lastUpdate = origin.last_fetch ?: 0L,
            nextUpdate = 0L,
            initialized = initialized,
            viewer = viewer,
            chapterFlags = chapterFlags,
            coverLastModified = 0L,
            dateAdded = dateAdded,
            filteredScanlators = null,
            updateStrategy = updateStrategy,
            calculateInterval = 0L,
            lastModifiedAt = lastModifiedAt,
            favoriteModifiedAt = favoriteModifiedAt,
            version = version,
            isSyncing = 0L,
            notes = notes,
            memo = memo,
        )
        return sq.lastRowId().executeAsOne()
    }

    private fun Database.applyInfoFromHeaderIfPresent(ownerId: Long, header: JsonObject?) {
        if (header == null) return
        val restored = runCatching { recordOf(stripManifestFromHeader(header).withObjectMemo()).getMangaImpl() }.getOrNull()
            ?: return
        mangasQueries.update(
            source = null,
            url = null,
            artist = restored.ogArtist?.takeIf { it.isNotBlank() },
            author = restored.ogAuthor?.takeIf { it.isNotBlank() },
            description = restored.ogDescription?.takeIf { it.isNotBlank() },
            genre = restored.ogGenre?.takeIf { it.isNotEmpty() }?.let(StringListColumnAdapter::encode),
            title = restored.ogTitle.takeIf { it.isNotBlank() },
            status = restored.ogStatus.takeIf { it != 0L },
            thumbnailUrl = restored.ogThumbnailUrl?.takeIf { it.isNotBlank() },
            favorite = null,
            lastUpdate = null,
            nextUpdate = null,
            initialized = null,
            viewer = null,
            chapterFlags = null,
            coverLastModified = null,
            dateAdded = null,
            updateStrategy = null,
            calculateInterval = null,
            version = null,
            isSyncing = null,
            notes = null,
            memo = null,
            mangaId = ownerId,
        )
    }

    private suspend fun Database.liveStateAndTrackers(ownerId: Long): Pair<JsonObject, List<JsonObject>> {
        val liveManga = mangasQueries.getMangaById(ownerId, MangaMapper::mapManga).executeAsOne()
        val liveRecord = recordJson(creator(listOf(liveManga), BackupOptions()).single())
        val sortedCats = liveRecord["categories"]?.jsonArray?.distinct()?.sortedBy { it.jsonPrimitive.long }?.let { JsonArray(it) }
        val liveStateFields = liveRecord.only(STATE_FIELDS).let { fields ->
            if (sortedCats != null) JsonObject(fields + ("categories" to sortedCats)) else fields
        }
        val liveState = JsonObject(ProtoMessage.MANGA.canonical(liveStateFields) + ("favorite" to JsonPrimitive(liveManga.favorite)))
        val liveTrackers = liveRecord.items("tracking").sortedBy { it.number("syncId") }
        return liveState to liveTrackers
    }

    private fun bumpGeneration(
        newOwnerKey: OriginKey,
        prevDbGen: Long,
        oldOwnerKey: OriginKey? = null,
    ): Long {
        val held = fences?.load().orEmpty()
        val prevFence = maxOf(
            held[newOwnerKey]?.generation ?: 0L,
            oldOwnerKey?.let { held[it]?.generation } ?: 0L,
        )
        val targetGen = maxOf(prevDbGen, prevFence) + 1L
        if (fences == null) return targetGen
        var bumped = fences.bump(newOwnerKey)
        while (bumped < targetGen) {
            bumped = fences.bump(newOwnerKey)
        }
        return bumped
    }

    private fun headerOf(record: JsonObject): JsonObject = record.without(
        listOf("chapters", "history", "tracking") +
            if (record.number("source") == MERGED_SOURCE_ID) listOf("mergedMangaReferences") else emptyList(),
    )

    private fun stripManifestFromHeader(header: JsonObject): JsonObject {
        val rawMemo = header.text("memo") ?: return header
        val obj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(rawMemo) as? JsonObject }.getOrNull()
            ?: return header
        if ("tsuzukiMerge" !in obj) return header
        val cleaned = JsonObject(obj - "tsuzukiMerge")
        return JsonObject(header + ("memo" to JsonPrimitive(cleaned.toString())))
    }

    private fun checkStop(stopAfterStage: Int?, stage: Int) {
        if (stopAfterStage != null && stopAfterStage <= stage) {
            throw StoppedAfterEditStage(stage)
        }
    }

    companion object {
        const val STAGE_PREPARE = 1
        const val STAGE_CHAPTERS = 2
        const val STAGE_MEMBERSHIP = 3
        const val STAGE_JOURNAL = 4
        const val UPDATE_MERGED_FIRST_REASON =
            "Merged titles have to be updated first (Settings, Advanced)."
    }
}
