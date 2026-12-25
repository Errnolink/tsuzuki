package exh.favorites

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.online.all.EHentai
import dev.errnolink.tsuzuki.ehentai.EhStop
import dev.errnolink.tsuzuki.ehentai.EhTraffic
import dev.errnolink.tsuzuki.ehentai.FavoriteWriter
import dev.errnolink.tsuzuki.ehentai.ehStop
import dev.errnolink.tsuzuki.extension.builtInEhSource
import eu.kanade.tachiyomi.util.system.toast
import exh.GalleryAddEvent
import exh.GalleryAdder
import exh.eh.EHentaiUpdateHelper
import exh.eh.EHentaiUpdateWorker
import exh.log.ResettableLogger
import exh.log.safeXLogTag
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import exh.source.isEhBasedManga
import exh.util.ThrottleManager
import exh.util.createPartialWakeLock
import exh.util.createWifiLock
import exh.util.ignore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.Request
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.interactor.UpdateCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryUpdate
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import kotlin.time.Duration.Companion.seconds

class FavoritesSyncHelper(val context: Context) {
    private val getLibraryManga: GetLibraryManga by injectLazy()
    private val getCategories: GetCategories by injectLazy()
    private val getManga: GetManga by injectLazy()
    private val updateManga: UpdateManga by injectLazy()
    private val setMangaCategories: SetMangaCategories by injectLazy()
    private val createCategoryWithName: CreateCategoryWithName by injectLazy()
    private val updateCategory: UpdateCategory by injectLazy()

    private val getChaptersByMangaId: GetChaptersByMangaId by injectLazy()
    private val updateHelper: EHentaiUpdateHelper by injectLazy()

    private val exhPreferences: ExhPreferences by injectLazy()

    private lateinit var exh: EHentai

    private val storage by lazy { LocalFavoritesStorage() }

    private val galleryAdder by lazy { GalleryAdder() }

    private val throttleManager by lazy { ThrottleManager() }

    private val writer by lazy {
        FavoriteWriter(exh.client) {
            logger()?.w(context.stringResource(SYMR.strings.favorites_sync_network_error), it)
        }
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // KMK -->
    private val logger = ResettableLogger { safeXLogTag() }
    // KMK <--

    val status: MutableStateFlow<FavoritesSyncStatus> = MutableStateFlow(FavoritesSyncStatus.Idle)

    private var running: Job? = null

    /** Ends a sync that has not yet reached the library, which then stays as it was. The next sync finds the same work. */
    @Synchronized
    fun stop() {
        if (status.value.canStop) running?.cancel()
    }

    @Synchronized
    fun runSync(scope: CoroutineScope) {
        if (status.value !is FavoritesSyncStatus.Idle) {
            return
        }

        status.value = FavoritesSyncStatus.Initializing

        running = scope.launch(Dispatchers.IO) {
            try {
                beginSync()
            } catch (e: CancellationException) {
                status.value = FavoritesSyncStatus.Idle
                throw e
            }
        }
    }

    private suspend fun beginSync() {
        // Check if logged in
        val accountSource = Injekt.get<SourceManager>().builtInEhSource(context, exh = true)
        if (!exhPreferences.enableExhentai().get() || accountSource == null) {
            status.value = FavoritesSyncStatus.SyncError.NotLoggedInSyncError
            return
        }
        exh = accountSource

        // Validate library state
        status.value = FavoritesSyncStatus.Processing.VerifyingLibrary
        val libraryManga = getLibraryManga.await()
        val seenManga = HashSet<Long>(libraryManga.size)
        libraryManga.forEach { (manga) ->
            if (!manga.isEhBasedManga()) return@forEach

            if (manga.id in seenManga) {
                val inCategories = getCategories.await(manga.id)
                status.value = FavoritesSyncStatus.BadLibraryState
                    .MangaInMultipleCategories(manga.id, manga.title, inCategories.map { it.name })

                logger()?.w(context.stringResource(SYMR.strings.favorites_sync_gallery_multiple_categories_error, manga.id))
                return
            } else {
                seenManga += manga.id
            }
        }

        // Download remote favorites
        val favorites = try {
            status.value = FavoritesSyncStatus.Processing.DownloadingFavorites
            exh.fetchFavorites()
        } catch (e: EHentai.NotLoggedInException) {
            // Stop before the checkpoint is compared: an empty list would remove every synced gallery
            status.value = FavoritesSyncStatus.SyncError.NotLoggedInSyncError
            logger()?.e(context.stringResource(SYMR.strings.favorites_sync_could_not_fetch), e)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status.value = siteClosed(e.ehStop()) ?: FavoritesSyncStatus.SyncError.FailedToFetchFavorites
            logger()?.e(context.stringResource(SYMR.strings.favorites_sync_could_not_fetch), e)
            return
        }

        val errorList = mutableListOf<FavoritesSyncStatus.SyncError.GallerySyncError>()

        try {
            // Take wake + wifi locks
            ignore { wakeLock?.release() }
            wakeLock = ignore { context.createPartialWakeLock("teh:ExhFavoritesSyncWakelock") }
            ignore { wifiLock?.release() }
            wifiLock = ignore { context.createWifiLock("teh:ExhFavoritesSyncWifi") }

            // Do not update galleries while syncing favorites
            EHentaiUpdateWorker.cancelBackground(context)

            status.value = FavoritesSyncStatus.Processing.CalculatingRemoteChanges
            val remoteChanges = storage.getChangedRemoteEntries(favorites.first)
            val localChanges = if (exhPreferences.exhReadOnlySync().get()) {
                null // Do not build local changes if they are not going to be applied
            } else {
                status.value = FavoritesSyncStatus.Processing.CalculatingLocalChanges
                storage.getChangedDbEntries()
            }

            // Tsuzuki: the library comes last. Whatever ends the sync at the site, a ban above all, leaves it as it was.
            val galleries = readGalleries(errorList, remoteChanges.added)
            if (localChanges != null) {
                applyChangeSetToRemote(errorList, localChanges)
            }

            // Apply remote categories
            currentCoroutineContext().ensureActive()
            status.value = FavoritesSyncStatus.Processing.SyncingCategoryNames
            // Half of this would look like changes the reader made, and the next sync would send them to the site
            withContext(NonCancellable) {
                applyRemoteCategories(favorites.second)
                applyChangeSetToLocal(remoteChanges.removed, galleries)

                status.value = FavoritesSyncStatus.Processing.CleaningUp
                storage.snapshotEntries()
            }

            withUIContext {
                context.toast(SYMR.strings.favorites_sync_complete)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IgnoredException) {
            // Do not display error as this error has already been reported
            logger()?.w(context.stringResource(SYMR.strings.favorites_sync_ignoring_exception), e)
            return
        } catch (e: Exception) {
            status.value = FavoritesSyncStatus.SyncError.UnknownSyncError(e.message.orEmpty())
            logger()?.e(context.stringResource(SYMR.strings.favorites_sync_sync_error), e)
            return
        } finally {
            // Release wake + wifi locks
            ignore {
                wakeLock?.release()
                wakeLock = null
            }
            ignore {
                wifiLock?.release()
                wifiLock = null
            }

            // Update galleries again!
            EHentaiUpdateWorker.scheduleBackground(context)
        }

        if (errorList.isEmpty()) {
            status.value = FavoritesSyncStatus.Idle
        } else {
            status.value = FavoritesSyncStatus.CompleteWithErrors(errorList)
        }
    }

    private suspend fun applyRemoteCategories(categories: List<String>) {
        val localCategories = getCategories.await()
            .filterNot(Category::isSystemCategory)

        categories.forEachIndexed { index, remote ->
            val local = localCategories.getOrElse(index) {
                when (val createCategoryWithNameResult = createCategoryWithName.await(remote)) {
                    is CreateCategoryWithName.Result.InternalError -> throw createCategoryWithNameResult.error
                    is CreateCategoryWithName.Result.Success -> createCategoryWithNameResult.category
                }
            }

            // Ensure consistent ordering and naming
            if (local.name != remote || local.order != index.toLong()) {
                val result = updateCategory.await(
                    CategoryUpdate(
                        id = local.id,
                        order = index.toLong().takeIf { it != local.order },
                        name = remote.takeIf { it != local.name },
                    ),
                )
                if (result is UpdateCategory.Result.Error) {
                    throw result.error
                }
            }
        }
    }

    private suspend fun addGalleryRemote(errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>, gallery: FavoriteEntry) {
        val url = "${exh.baseUrl}/gallerypopups.php?gid=${gallery.gid}&t=${gallery.token}&act=addfav"

        val request = POST(
            url = url,
            body = FormBody.Builder()
                .add("favcat", gallery.category.toString())
                .add("favnote", "")
                .add("apply", "Add to Favorites")
                .add("update", "1")
                .build(),
        )

        if (!writeRemote(request)) {
            val error = FavoritesSyncStatus.SyncError.GallerySyncError.UnableToAddGalleryToRemote(
                gallery.title,
                gallery.gid,
            )

            if (exhPreferences.exhLenientSync().get()) {
                errorList += error
            } else {
                status.value = error
                throw IgnoredException(error)
            }
        }
    }

    private fun siteClosed(why: EhStop?): FavoritesSyncStatus.SyncError? = when (why) {
        EhStop.BANNED -> FavoritesSyncStatus.SyncError.Banned
        EhStop.TOO_MANY -> FavoritesSyncStatus.SyncError.AskedToWait(EhTraffic.shared.minutesLeft(why))
        EhStop.IMAGE_LIMIT -> FavoritesSyncStatus.SyncError.ImageLimit
        else -> null
    }

    /** False when the site did not take it. Ends the sync, also a lenient one, when the site wants no more of it. */
    private suspend fun writeRemote(request: Request): Boolean = try {
        writer.send(request)
    } catch (e: FavoriteWriter.Stopped) {
        status.value = e.reason
        throw IgnoredException(e.reason)
    }

    internal suspend fun applyChangeSetToRemote(
        errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>,
        changeSet: ChangeSet,
    ) {
        // Apply removals
        if (changeSet.removed.isNotEmpty()) {
            status.value = FavoritesSyncStatus.Processing.RemovingRemoteGalleries(changeSet.removed.size)

            val formBody = FormBody.Builder()
                .add("ddact", "delete")
                .add("apply", "Apply")

            // Add change set to form
            changeSet.removed.forEach {
                formBody.add("modifygids[]", it.gid)
            }

            val request = POST(
                url = "https://exhentai.org/favorites.php",
                body = formBody.build(),
            )

            if (!writeRemote(request)) {
                if (exhPreferences.exhLenientSync().get()) {
                    errorList += FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote
                } else {
                    status.value = FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote
                    throw IgnoredException(FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote)
                }
            }
        }

        // Apply additions
        throttleManager.resetThrottle()
        changeSet.added.forEachIndexed { index, it ->
            status.value = FavoritesSyncStatus.Processing.AddingGalleryToRemote(
                index = index + 1,
                total = changeSet.added.size,
                isThrottling = needWarnThrottle(),
                title = it.title,
            )

            throttleManager.throttle()

            addGalleryRemote(errorList, it)
        }
    }

    /** Reads the galleries that are new on the site. Nothing of the library changes here. */
    internal suspend fun readGalleries(
        errorList: MutableList<FavoritesSyncStatus.SyncError.GallerySyncError>,
        added: List<FavoriteEntry>,
    ): List<Pair<FavoriteEntry, Manga>> {
        val galleries = mutableListOf<Pair<FavoriteEntry, Manga>>()

        throttleManager.resetThrottle()
        added.forEachIndexed { index, it ->
            status.value = FavoritesSyncStatus.Processing.AddingGalleryToLocal(
                index = index + 1,
                total = added.size,
                isThrottling = needWarnThrottle(),
                title = it.title,
            )

            throttleManager.throttle()

            // Import using gallery adder
            val result = galleryAdder.addGallery(
                context = context,
                url = "${exh.baseUrl}${it.getUrl()}",
                fav = false,
                forceSource = exh,
                throttleFunc = throttleManager::throttle,
                retry = 3,
            )
            // The gallery adder reports a cancelled sync as a failed gallery
            currentCoroutineContext().ensureActive()

            // The site wants no more requests, so a lenient sync ends here too
            (siteClosed(EhTraffic.shared.closed()) ?: siteClosed((result as? GalleryAddEvent.Fail.Error)?.cause?.ehStop()))?.let {
                status.value = it
                throw IgnoredException(it)
            }

            if (result is GalleryAddEvent.Fail) {
                if (result is GalleryAddEvent.Fail.NotFound) {
                    logger()?.e(context.stringResource(SYMR.strings.favorites_sync_remote_not_exist, it.getUrl()))
                    // Skip this gallery, it no longer exists
                    return@forEachIndexed
                }

                val error = when (result) {
                    is GalleryAddEvent.Fail.Error -> FavoritesSyncStatus.SyncError.GallerySyncError.GalleryAddFail(it.title, result.logMessage)
                    is GalleryAddEvent.Fail.UnknownType -> FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail(it.title, result.galleryUrl)
                    is GalleryAddEvent.Fail.UnknownSource -> FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail(it.title, result.galleryUrl)
                }

                if (exhPreferences.exhLenientSync().get()) {
                    errorList += error
                } else {
                    status.value = error
                    throw IgnoredException(error)
                }
            } else if (result is GalleryAddEvent.Success) {
                galleries += it to result.manga
            }
        }
        return galleries
    }

    internal suspend fun applyChangeSetToLocal(removed: List<FavoriteEntry>, added: List<Pair<FavoriteEntry, Manga>>) {
        val removedManga = mutableListOf<Manga>()

        // Apply removals
        removed.forEachIndexed { index, it ->
            status.value = FavoritesSyncStatus.Processing.RemovingGalleryFromLocal(
                index = index + 1,
                total = removed.size,
            )
            val url = it.getUrl()

            // Consider both EX and EH sources
            listOf(
                EXH_SOURCE_ID,
                EH_SOURCE_ID,
            ).forEach {
                val manga = getManga.await(url, it)

                if (manga?.favorite == true) {
                    updateManga.awaitUpdateFavorite(manga.id, false)
                    removedManga += manga
                }
            }
        }

        // Can't do too many DB OPs in one go
        removedManga.forEach {
            setMangaCategories.await(it.id, emptyList())
        }

        val insertedMangaCategories = mutableListOf<Pair<Long, Manga>>()
        val categories = getCategories.await()
            .filterNot(Category::isSystemCategory)

        // Apply additions
        added.forEach { (entry, manga) ->
            updateManga.awaitUpdateFavorite(manga.id, true)
            // SY --> The gallery may be a new version of one already in the library, which then takes its place
            insertedMangaCategories += categories[entry.category].id to acceptedRoot(manga.copy(favorite = true))
            // SY <--
        }

        // Can't do too many DB OPs in one go
        insertedMangaCategories.forEach { (category, manga) ->
            setMangaCategories.await(manga.id, listOf(category))
        }
    }

    // SY -->
    private suspend fun acceptedRoot(manga: Manga): Manga {
        val chapters = getChaptersByMangaId.await(manga.id)
        if (chapters.isEmpty()) return manga
        return updateHelper.findAcceptedRootAndDiscardOthers(manga.source, chapters).first.manga
    }
    // SY <--

    private fun needWarnThrottle() =
        throttleManager.throttleTime >= THROTTLE_WARN

    class IgnoredException(message: FavoritesSyncStatus.SyncError) : RuntimeException(message.toString())

    companion object {
        private val THROTTLE_WARN = 1.seconds
    }
}

@Serializable
sealed class FavoritesSyncStatus {
    /** While the sync only reads and writes at the site. Its last part changes the library and is never cut in two. */
    val canStop: Boolean
        get() = when (this) {
            Initializing -> true
            Processing.SyncingCategoryNames, is Processing.RemovingGalleryFromLocal, Processing.CleaningUp -> false
            is Processing -> true
            else -> false
        }

    @Serializable
    sealed class SyncError : FavoritesSyncStatus() {
        @Serializable
        data object NotLoggedInSyncError : SyncError()

        @Serializable
        data object FailedToFetchFavorites : SyncError()

        @Serializable
        data class UnknownSyncError(val message: String) : SyncError()

        /** The site banned the reader's address for a while. */
        @Serializable
        data object Banned : SyncError()

        /** The site asked for a longer pause than a sync can hold. */
        @Serializable
        data class AskedToWait(val minutes: Int?) : SyncError()

        /** The site showed its image limit in place of a page. */
        @Serializable
        data object ImageLimit : SyncError()

        /** The site refused a write. */
        @Serializable
        data class Refused(val code: Int) : SyncError()

        /** The site answered a write with a page that does not belong to favorites. */
        @Serializable
        data class Unexpected(val text: String) : SyncError()

        @Serializable
        sealed class GallerySyncError : SyncError() {
            @Serializable
            data class UnableToAddGalleryToRemote(val title: String, val gid: String) : GallerySyncError()

            @Serializable
            data object UnableToDeleteFromRemote : GallerySyncError()

            @Serializable
            data class GalleryAddFail(val title: String, val reason: String) : GallerySyncError()

            @Serializable
            data class InvalidGalleryFail(val title: String, val url: String) : GallerySyncError()
        }
    }

    @Serializable
    data object Idle : FavoritesSyncStatus()

    @Serializable
    sealed class BadLibraryState : FavoritesSyncStatus() {
        @Serializable
        data class MangaInMultipleCategories(
            val mangaId: Long,
            val mangaTitle: String,
            val categories: List<String>,
        ) : BadLibraryState()
    }

    @Serializable
    data object Initializing : FavoritesSyncStatus()

    @Serializable
    sealed class Processing : FavoritesSyncStatus() {
        data object VerifyingLibrary : Processing()
        data object DownloadingFavorites : Processing()
        data object CalculatingRemoteChanges : Processing()
        data object CalculatingLocalChanges : Processing()
        data object SyncingCategoryNames : Processing()
        data class RemovingRemoteGalleries(val galleryCount: Int) : Processing()
        data class AddingGalleryToRemote(
            val index: Int,
            val total: Int,
            val isThrottling: Boolean,
            val title: String,
        ) : Processing()
        data class RemovingGalleryFromLocal(
            val index: Int,
            val total: Int,
        ) : Processing()
        data class AddingGalleryToLocal(
            val index: Int,
            val total: Int,
            val isThrottling: Boolean,
            val title: String,
        ) : Processing()
        data object CleaningUp : Processing()
    }

    @Serializable
    data class CompleteWithErrors(val messages: List<SyncError.GallerySyncError>) : FavoritesSyncStatus()
}
