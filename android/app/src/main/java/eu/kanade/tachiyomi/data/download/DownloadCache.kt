package eu.kanade.tachiyomi.data.download

import android.app.Application
import android.content.Context
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import logcat.LogPriority
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Cache where we dump the downloads directory from the filesystem. This class is needed because
 * directory checking is expensive and it slows down the app. The cache is invalidated by the time
 * defined in [renewInterval] as we don't have any control over the filesystem and the user can
 * delete the folders at any time without the app noticing.
 */
class DownloadCache(
    private val context: Context,
    private val provider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    // Tsuzuki: made off the main thread, as the first screen makes this cache
    private val extensionManager: Lazy<ExtensionManager> = lazy { Injekt.get() },
    private val storageManager: StorageManager = Injekt.get(),
) {

    private val scope = CoroutineScope(Dispatchers.IO)

    // KMK -->
    private val downloadPreferences: DownloadPreferences = Injekt.get()
    // KMK <--

    private val _changes: Channel<Unit> = Channel(Channel.UNLIMITED)
    val changes = _changes.receiveAsFlow()
        .onStart { emit(Unit) }
        .shareIn(scope, SharingStarted.Lazily, 1)

    /**
     * The interval after which this cache should be invalidated. 1 hour shouldn't cause major
     * issues, as the cache is only used for UI feedback.
     */
    private val renewInterval // = 1.hours.inWholeMilliseconds
        // KMK -->
        get() = downloadPreferences.downloadCacheRenewInterval().get()
            .hours.inWholeMilliseconds
    // KMK <--

    /**
     * The last time the cache was refreshed.
     */
    @Volatile
    private var lastRenew = 0L
    private var renewalJob: Job? = null

    private val _isInitializing = MutableStateFlow(false)
    val isInitializing = _isInitializing
        .debounce(1000L) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    private val diskCacheFile: File
        get() = File(context.cacheDir, "dl_index_cache_v3")

    private val rootDownloadsDirMutex = Mutex()
    @Volatile
    private var rootDownloadsDir = RootDirectory(null)

    init {
        // Attempt to read cache file
        scope.launch {
            rootDownloadsDirMutex.withLock {
                // Tsuzuki: asks the chosen folder's provider, so it is done here and not by the first screen
                val folder = storageManager.getDownloadsDirectory()
                rootDownloadsDir = RootDirectory(folder)
                try {
                    if (diskCacheFile.exists()) {
                        val diskCache = diskCacheFile.inputStream().use {
                            ProtoBuf.decodeFromByteArray<RootDirectory>(it.readBytes())
                        }
                        // An index of another folder says nothing of this one: it was moved or chosen anew while the app was closed.
                        if (diskCache.dir?.uri?.toString() != folder?.uri?.toString()) {
                            diskCacheFile.delete()
                        } else {
                            // KMK -->
                            // The disk cache stores a folder shared by several source ids once per id, so link
                            // those ids to one copy again, as renewCache does
                            val sourceDirsByUri = (diskCache.sourceDirs.values + diskCache.namedSourceDirs.values)
                                .mapNotNull { sourceDir -> sourceDir.dir?.uri?.let { it to sourceDir } }
                                .toMap()
                            diskCache.sourceDirs = diskCache.sourceDirs.mapValues { (_, sourceDir) ->
                                sourceDir.dir?.uri?.let { sourceDirsByUri[it] } ?: sourceDir
                            }
                            diskCache.namedSourceDirs = if (diskCache.namedSourceDirs.isNotEmpty()) {
                                diskCache.namedSourceDirs.mapValues { (_, sourceDir) ->
                                    sourceDir.dir?.uri?.let { sourceDirsByUri[it] } ?: sourceDir
                                }
                            } else {
                                diskCache.sourceDirs.values
                                    .mapNotNull { sourceDir -> sourceDir.dir?.name?.lowercase()?.let { it to sourceDir } }
                                    .toMap()
                            }
                            // KMK <--
                            rootDownloadsDir = diskCache
                            // An index written before folders were kept by name can lack a preserved one, so the
                            // folders are read again before the index is trusted
                            lastRenew = if (diskCache.namedSourceDirs.isEmpty() && diskCache.sourceDirs.isNotEmpty()) {
                                0L
                            } else {
                                System.currentTimeMillis()
                            }
                        }
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Failed to initialize from disk cache" }
                    diskCacheFile.delete()
                }
            }
        }

        storageManager.changes
            .onEach { invalidateCache() }
            .launchIn(scope)
    }

    private fun findCachedSourceDir(sourceId: Long, sourceDirName: String?): SourceDirectory? =
        findCachedSourceDir(rootDownloadsDir, sourceId, sourceDirName)

    private fun findCachedSourceDir(root: RootDirectory, sourceId: Long, sourceDirName: String?): SourceDirectory? {
        if (!sourceDirName.isNullOrBlank()) {
            return root.namedSourceDirs[sourceDirName.lowercase()]
                ?: root.sourceDirs.values
                    .firstOrNull { it.dir?.name.equals(sourceDirName, ignoreCase = true) }
        }
        return root.sourceDirs[sourceId]
    }

    fun getDownloadedChapterIds(chapters: List<Chapter>, mangaTitle: String, sourceId: Long): Set<Long> =
        getDownloadedChapterIds(chapters, mangaTitle, sourceId, null, null)

    fun getDownloadedChapterIds(
        chapters: List<Chapter>,
        mangaTitle: String,
        sourceId: Long,
        sourceDirName: String?,
        mangaDirName: String?,
    ): Set<Long> {
        renewCache()

        val resolvedMangaDir = mangaDirName?.takeIf { it.isNotBlank() } ?: provider.getMangaDirName(mangaTitle)
        val sourceDir = findCachedSourceDir(sourceId, sourceDirName)
        if (sourceDir != null) {
            val cached = sourceDir.mangaDirs[resolvedMangaDir]?.chapterDirs ?: return emptySet()
            if (cached.isEmpty()) return emptySet()
            return chapters
                .filter { chapter ->
                    provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                        .any { it in cached }
                }
                .mapTo(HashSet()) { it.id }
        }
        if (lastRenew == 0L && !sourceDirName.isNullOrBlank()) {
            val source = sourceManager.getOrStub(sourceId)
            val diskDir = provider.findMangaDir(mangaTitle, source, sourceDirName, resolvedMangaDir) ?: return emptySet()
            return chapters
                .filter { chapter ->
                    provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                        .any { diskDir.findFile(it) != null }
                }
                .mapTo(HashSet()) { it.id }
        }
        return emptySet()
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param chapterUrl the url of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     * @param skipCache whether to skip the directory cache and check in the filesystem.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        skipCache: Boolean,
    ): Boolean = isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId, skipCache, null, null)

    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        skipCache: Boolean,
        sourceDirName: String?,
        mangaDirName: String?,
    ): Boolean {
        if (skipCache) {
            val source = sourceManager.getOrStub(sourceId)
            return provider.findChapterDir(
                chapterName,
                chapterScanlator,
                chapterUrl,
                mangaTitle,
                source,
                sourceDirName,
                mangaDirName,
            ) != null
        }

        renewCache()

        val resolvedMangaDir = mangaDirName?.takeIf { it.isNotBlank() } ?: provider.getMangaDirName(mangaTitle)
        val sourceDir = findCachedSourceDir(sourceId, sourceDirName)
        if (sourceDir != null) {
            val mangaDir = sourceDir.mangaDirs[resolvedMangaDir] ?: return false
            return provider.getValidChapterDirNames(
                chapterName,
                chapterScanlator,
                chapterUrl,
            ).any { it in mangaDir.chapterDirs }
        }
        if (lastRenew == 0L && !sourceDirName.isNullOrBlank()) {
            val source = sourceManager.getOrStub(sourceId)
            return provider.findChapterDir(
                chapterName,
                chapterScanlator,
                chapterUrl,
                mangaTitle,
                source,
                sourceDirName,
                resolvedMangaDir,
            ) != null
        }
        return false
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getTotalDownloadCount(): Int {
        renewCache()

        // The disk index stores a folder shared by several ids (or namedSourceDirs) as one instance
        val root = rootDownloadsDir
        return (root.sourceDirs.values + root.namedSourceDirs.values).distinct().sumOf { sourceDir ->
            sourceDir.mangaDirs.values.sumOf { mangaDir -> mangaDir.chapterDirs.size }
        }
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     * This method is quick, but might count other junk files
     * It's still maybe useful while developing the clean-up features
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int =
        getDownloadCount(manga.ogTitle, manga.source, null, null)

    fun getDownloadCount(
        mangaTitle: String,
        sourceId: Long,
        sourceDirName: String?,
        mangaDirName: String?,
    ): Int {
        renewCache()

        val resolvedMangaDir = mangaDirName?.takeIf { it.isNotBlank() } ?: provider.getMangaDirName(mangaTitle)
        findCachedSourceDir(sourceId, sourceDirName)?.let { sourceDir ->
            return sourceDir.mangaDirs[resolvedMangaDir]?.chapterDirs?.size ?: 0
        }
        if (lastRenew == 0L && !sourceDirName.isNullOrBlank()) {
            val source = sourceManager.getOrStub(sourceId)
            val diskDir = provider.findMangaDir(mangaTitle, source, sourceDirName, resolvedMangaDir) ?: return 0
            return diskDir.listFiles().orEmpty().count {
                val name = it.name
                !name.isNullOrBlank() &&
                    !name.endsWith(Downloader.TMP_DIR_SUFFIX) &&
                    (it.isDirectory || (it.isFile && it.extension == "cbz"))
            }
        }
        return 0
    }

    suspend fun getDownloadCounts(mangas: Sequence<Manga>): Map<Long, Int> {
        renewCache()
        return rootDownloadsDirMutex.withLock {
            mangas.associate { manga ->
                val count = rootDownloadsDir.sourceDirs[manga.source]
                    ?.mangaDirs?.get(provider.getMangaDirName(manga.ogTitle))
                    ?.chapterDirs?.size ?: 0
                manga.id to count
            }
        }
    }

    suspend fun getDownloadCounts(
        mangas: Sequence<Manga>,
        convertedOriginsByManga: Map<Long, List<MergeOrigin>>,
    ): Map<Long, Int> {
        if (convertedOriginsByManga.isEmpty()) return getDownloadCounts(mangas)
        renewCache()
        return rootDownloadsDirMutex.withLock {
            mangas.associate { manga ->
                val origins = convertedOriginsByManga[manga.id]
                val count = if (!origins.isNullOrEmpty()) {
                    origins
                        .distinctBy { origin ->
                            val originTitle = origin.asOriginManga(manga).ogTitle
                            (origin.sourceDir?.takeIf { it.isNotBlank() } ?: origin.source.toString()) to
                                (origin.titleDir?.takeIf { it.isNotBlank() } ?: originTitle)
                        }
                        .sumOf { origin ->
                            val originTitle = origin.asOriginManga(manga).ogTitle
                            val resolvedMangaDir = origin.titleDir?.takeIf { it.isNotBlank() }
                                ?: provider.getMangaDirName(originTitle)
                            val sourceDir = findCachedSourceDir(origin.source, origin.sourceDir)
                            sourceDir?.mangaDirs?.get(resolvedMangaDir)?.chapterDirs?.size
                                // The index is not ready yet: the disk is asked, as it always was
                                ?: if (sourceDir == null && lastRenew == 0L) {
                                    getDownloadCount(originTitle, origin.source, origin.sourceDir, origin.titleDir)
                                } else {
                                    0
                                }
                        }
                } else {
                    rootDownloadsDir.sourceDirs[manga.source]
                        ?.mangaDirs?.get(provider.getMangaDirName(manga.ogTitle))
                        ?.chapterDirs?.size ?: 0
                }
                manga.id to count
            }
        }
    }

    /**
     * Adds a chapter that has just been download to this cache.
     *
     * @param chapterDirName the downloaded chapter's directory name.
     * @param mangaUniFile the directory of the manga.
     * @param manga the manga of the chapter.
     */
    suspend fun addChapter(
        chapterDirName: String,
        mangaUniFile: UniFile,
        manga: Manga,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        rootDownloadsDirMutex.withLock {
            // Retrieve the cached source directory or cache a new one
            var sourceDir = findCachedSourceDir(manga.source, sourceDirName)
            if (sourceDir == null) {
                val source = sourceManager.getOrStub(manga.source)
                val sourceUniFile = provider.findSourceDir(source, sourceDirName) ?: return
                val resolvedSourceDirName = sourceDirName?.takeIf { it.isNotBlank() } ?: sourceUniFile.name
                // A folder another source id already kept under this name stays one copy
                sourceDir = resolvedSourceDirName?.let { rootDownloadsDir.namedSourceDirs[it.lowercase()] }
                    ?: SourceDirectory(sourceUniFile)
                if (!resolvedSourceDirName.isNullOrBlank()) {
                    rootDownloadsDir.namedSourceDirs += resolvedSourceDirName.lowercase() to sourceDir
                }
                if (sourceDirName.isNullOrBlank() ||
                    provider.getSourceDirName(source).equals(sourceDirName, ignoreCase = true)
                ) {
                    rootDownloadsDir.sourceDirs += manga.source to sourceDir
                }
            }

            // Retrieve the cached manga directory or cache a new one
            val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() }
                ?: provider.getMangaDirName(/* SY --> */ manga.ogTitle /* SY <-- */)
            var mangaDir = sourceDir.mangaDirs[resolvedMangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += resolvedMangaDirName to mangaDir
            }

            // Save the chapter directory
            mangaDir.chapterDirs += chapterDirName
        }

        notifyChanges()
    }

    /**
     * Removes a chapter that has been deleted from this cache.
     *
     * @param chapter the chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapter(
        chapter: Chapter,
        manga: Manga,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = findCachedSourceDir(manga.source, sourceDirName) ?: return
            val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() }
                ?: provider.getMangaDirName(
                    // SY -->
                    manga.ogTitle,
                    // SY <--
                )
            val mangaDir = sourceDir.mangaDirs[resolvedMangaDirName] ?: return
            provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).forEach {
                if (it in mangaDir.chapterDirs) {
                    mangaDir.chapterDirs -= it
                }
            }
        }

        notifyChanges()
    }

    // SY -->
    suspend fun removeFolders(
        folders: List<String>,
        manga: Manga,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = findCachedSourceDir(manga.source, sourceDirName) ?: return
            val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() }
                ?: provider.getMangaDirName(manga.ogTitle)
            val mangaDir = sourceDir.mangaDirs[resolvedMangaDirName] ?: return
            folders.forEach { chapter ->
                if (chapter in mangaDir.chapterDirs) {
                    mangaDir.chapterDirs -= chapter
                }
            }
        }
    }

    // SY <--

    /**
     * Removes a list of chapters that have been deleted from this cache.
     *
     * @param chapters the list of chapter to remove.
     * @param manga the manga of the chapter.
     */
    suspend fun removeChapters(
        chapters: List<Chapter>,
        manga: Manga,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = findCachedSourceDir(manga.source, sourceDirName) ?: return
            val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() }
                ?: provider.getMangaDirName(
                    // SY -->
                    manga.ogTitle,
                    // SY <--
                )
            val mangaDir = sourceDir.mangaDirs[resolvedMangaDirName] ?: return
            chapters.forEach { chapter ->
                provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).forEach {
                    if (it in mangaDir.chapterDirs) {
                        mangaDir.chapterDirs -= it
                    }
                }
            }
        }

        notifyChanges()
    }

    /**
     * Removes a manga that has been deleted from this cache.
     *
     * @param manga the manga to remove.
     */
    suspend fun removeManga(
        manga: Manga,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = findCachedSourceDir(manga.source, sourceDirName) ?: return
            val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() }
                ?: provider.getMangaDirName(/* SY --> */ manga.ogTitle /* SY <-- */)
            if (sourceDir.mangaDirs.containsKey(resolvedMangaDirName)) {
                sourceDir.mangaDirs -= resolvedMangaDirName
            }
        }

        notifyChanges()
    }

    /**
     * Renames a manga in this cache.
     *
     * @param manga the manga being renamed.
     * @param mangaUniFile the manga's new directory.
     * @param newTitle the manga's new title.
     */
    suspend fun renameManga(manga: Manga, mangaUniFile: UniFile, newTitle: String) {
        rootDownloadsDirMutex.withLock {
            val sourceDir = rootDownloadsDir.sourceDirs[manga.source] ?: return
            val oldMangaDirName = provider.getMangaDirName(/* KMK --> */ manga.ogTitle /* KMK --> */)
            var oldChapterDirs: Set<String>? = null
            // Save the old name's cached chapter dirs
            if (sourceDir.mangaDirs.containsKey(oldMangaDirName)) {
                oldChapterDirs = sourceDir.mangaDirs[oldMangaDirName]?.chapterDirs
                sourceDir.mangaDirs -= oldMangaDirName
            }

            // Retrieve/create the cached manga directory for new name
            val newMangaDirName = provider.getMangaDirName(newTitle)
            var mangaDir = sourceDir.mangaDirs[newMangaDirName]
            if (mangaDir == null) {
                mangaDir = MangaDirectory(mangaUniFile)
                sourceDir.mangaDirs += newMangaDirName to mangaDir
            }

            // Add the old chapters to new name's cache
            if (!oldChapterDirs.isNullOrEmpty()) {
                mangaDir.chapterDirs += oldChapterDirs
            }
        }

        notifyChanges()
    }

    suspend fun removeSource(source: Source, sourceDirName: String? = null) {
        rootDownloadsDirMutex.withLock {
            val currentName = provider.getSourceDirName(source)
            if (!sourceDirName.isNullOrBlank() && !sourceDirName.equals(currentName, ignoreCase = true)) {
                rootDownloadsDir.namedSourceDirs -= sourceDirName.lowercase()
            } else {
                val removed = rootDownloadsDir.sourceDirs[source.id]
                rootDownloadsDir.sourceDirs -= source.id
                val key = (sourceDirName?.takeIf { it.isNotBlank() } ?: currentName).lowercase()
                if (removed == null || rootDownloadsDir.namedSourceDirs[key] === removed) {
                    rootDownloadsDir.namedSourceDirs -= key
                }
            }
        }

        notifyChanges()
    }

    fun invalidateCache() {
        lastRenew = 0L
        renewalJob?.cancel()
        diskCacheFile.delete()
        renewCache(
            // KMK -->
            renewInterval = 0L,
            // KMK <--
        )
    }

    // KMK -->
    fun cleanInvalidDownloads() {
        lastRenew = 0L
        renewalJob?.cancel()
        diskCacheFile.delete()
        renewCache()
    }
    // KMK <--

    /**
     * Renews the downloads cache.
     */
    private fun renewCache(
        // KMK -->
        renewInterval: Long = this.renewInterval,
        // KMK <--
    ) {
        // Avoid renewing cache if in the process nor too often
        if (lastRenew + renewInterval >= System.currentTimeMillis() ||
            // KMK -->
            renewInterval < 0L ||
            // KMK <--
            renewalJob?.isActive == true
        ) {
            return
        }

        renewalJob = scope.launchIO {
            if (lastRenew == 0L) {
                _isInitializing.emit(true)
            }

            // Try to wait until extensions and sources have loaded
            // SY -->
            var sources = emptyList<Source>()
            withTimeoutOrNull(30.seconds) {
                extensionManager.value.isInitialized.first { it }
                sourceManager.isInitialized.first { it }

                sources = getSources()
            }
            // SY <--

            // A stored stub can share its name with an installed source, so a folder can belong to several ids.
            // Preserved merge_origin.source_dir folders are indexed by folder name in namedSourceDirs so they
            // never overwrite the source's current directory in sourceDirs[sourceId].
            val sourceIdsByDirName = sources.groupBy({ provider.getSourceDirName(it).lowercase() }, { it.id })
            val preservedDirNames = if (isMergeUseEnabled()) {
                runCatching {
                    Injekt.get<tachiyomi.domain.manga.repository.MergeOriginRepository>()
                        .getAllActiveOriginsByMangaId()
                        .values
                        .flatten()
                        .mapNotNull { it.sourceDir?.takeIf { dir -> dir.isNotBlank() }?.lowercase() }
                        .toHashSet()
                }.getOrDefault(emptySet())
            } else {
                emptySet()
            }

            rootDownloadsDirMutex.withLock {
                val updatedRootDir = RootDirectory(storageManager.getDownloadsDirectory())

                val sourceDirs = HashMap<Long, SourceDirectory>()
                val namedSourceDirs = HashMap<String, SourceDirectory>()
                updatedRootDir.dir?.listFiles().orEmpty()
                    .filter { it.isDirectory && !it.name.isNullOrBlank() }
                    .forEach { dir ->
                        val key = dir.name!!.lowercase()
                        val ids = sourceIdsByDirName[key]
                        if (ids != null || key in preservedDirNames) {
                            val sourceDir = SourceDirectory(dir)
                            namedSourceDirs[key] = sourceDir
                            ids?.forEach { id -> sourceDirs[id] = sourceDir }
                        }
                    }
                updatedRootDir.sourceDirs = sourceDirs
                updatedRootDir.namedSourceDirs = namedSourceDirs

                (updatedRootDir.sourceDirs.values + updatedRootDir.namedSourceDirs.values).distinct().map { sourceDir ->
                    async {
                        sourceDir.mangaDirs = sourceDir.dir?.listFiles().orEmpty()
                            .filter { it.isDirectory && !it.name.isNullOrBlank() }
                            .associate { it.name!! to MangaDirectory(it) }

                        sourceDir.mangaDirs.values.forEach { mangaDir ->
                            val chapterDirs = mangaDir.dir?.listFiles().orEmpty()
                                .mapNotNull {
                                    when {
                                        // Ignore incomplete downloads
                                        it.name?.endsWith(Downloader.TMP_DIR_SUFFIX) == true -> null
                                        // Folder of images
                                        it.isDirectory -> it.name
                                        // CBZ files
                                        it.isFile && it.extension == "cbz" -> it.nameWithoutExtension
                                        // Anything else is irrelevant
                                        else -> null
                                    }
                                }
                                .toMutableSet()

                            mangaDir.chapterDirs = chapterDirs
                        }
                    }
                }
                    .awaitAll()

                rootDownloadsDir = updatedRootDir
            }

            _isInitializing.emit(false)
        }.also {
            it.invokeOnCompletion(onCancelling = true) { exception ->
                if (exception != null && exception !is CancellationException) {
                    logcat(LogPriority.ERROR, exception) { "DownloadCache: failed to create cache" }
                }
                lastRenew = System.currentTimeMillis()
                notifyChanges()
            }
        }

        // Mainly to notify the indexing notifier UI
        notifyChanges()
    }

    private fun getSources(): List<Source> {
        // SY -->
        return sourceManager.getVisibleOnlineSources() + sourceManager.getStubSources()
        // SY <--
    }

    private fun notifyChanges() {
        scope.launchNonCancellable {
            _changes.send(Unit)
        }
        updateDiskCache()
    }

    private var updateDiskCacheJob: Job? = null
    private fun updateDiskCache() {
        updateDiskCacheJob?.cancel()
        updateDiskCacheJob = scope.launchIO {
            delay(1000)
            ensureActive()
            try {
                val bytes = rootDownloadsDirMutex.withLock { ProtoBuf.encodeToByteArray(rootDownloadsDir) }
                ensureActive()
                diskCacheFile.writeBytes(bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(
                    priority = LogPriority.ERROR,
                    throwable = e,
                    message = { "Failed to write disk cache file" },
                )
            }
        }
    }
}

/**
 * Class to store the files under the root downloads directory.
 */
@Serializable
private class RootDirectory(
    // The numbers are fixed so an index written before folders were kept by name still reads.
    @ProtoNumber(1)
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    @ProtoNumber(2)
    @Volatile
    var sourceDirs: Map<Long, SourceDirectory> = mapOf(),
    @ProtoNumber(3)
    @Volatile
    var namedSourceDirs: Map<String, SourceDirectory> = mapOf(),
)

/**
 * Class to store the files under a source directory.
 */
@Serializable
private class SourceDirectory(
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    @Volatile
    var mangaDirs: Map<String, MangaDirectory> = mapOf(),
)

/**
 * Class to store the files under a manga directory.
 */
@Serializable
private class MangaDirectory(
    @Serializable(with = UniFileAsStringSerializer::class)
    val dir: UniFile?,
    // Readers can finish using the previous set while a writer publishes its replacement.
    @Volatile var chapterDirs: Set<String> = emptySet(),
)

private object UniFileAsStringSerializer : KSerializer<UniFile?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UniFile", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UniFile?) {
        return if (value == null) {
            encoder.encodeNull()
        } else {
            encoder.encodeString(value.uri.toString())
        }
    }

    override fun deserialize(decoder: Decoder): UniFile? {
        return if (decoder.decodeNotNullMark()) {
            UniFile.fromUri(Injekt.get<Application>(), decoder.decodeString().toUri())
        } else {
            decoder.decodeNull()
        }
    }
}
