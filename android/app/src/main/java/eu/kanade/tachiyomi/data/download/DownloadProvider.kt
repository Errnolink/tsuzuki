package eu.kanade.tachiyomi.data.download

import android.content.ContentResolver
import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.displayName
import eu.kanade.tachiyomi.util.lang.Hash.md5
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/**
 * This class is used to provide the directories where the downloads should be saved.
 * It uses the following path scheme: /<root downloads dir>/<source name>/<manga>/<chapter>
 *
 * @param context the application context.
 */
class DownloadProvider(
    private val context: Context,
    private val storageManager: StorageManager = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    // SY -->
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    // SY <--
) {

    private val downloadsDir: UniFile?
        get() = storageManager.getDownloadsDirectory()

    /**
     * Returns the download directory for a manga. For internal use only.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    internal fun getMangaDir(
        mangaTitle: String,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): Result<UniFile> {
        val downloadsDir = downloadsDir
        if (downloadsDir == null) {
            logcat(LogPriority.ERROR) { "Failed to create download directory" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_download_directory)),
            )
        }

        val resolvedSourceDirName = sourceDirName?.takeIf { it.isNotBlank() } ?: getSourceDirName(source)
        val sourceDir = downloadsDir.createDirectory(resolvedSourceDirName)
        if (sourceDir == null) {
            val displayablePath = downloadsDir.displayablePath + "/$resolvedSourceDirName"
            logcat(LogPriority.ERROR) { "Failed to create source download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        val resolvedMangaDirName = mangaDirName?.takeIf { it.isNotBlank() } ?: getMangaDirName(mangaTitle)
        val mangaDir = sourceDir.createDirectory(resolvedMangaDirName)
        if (mangaDir == null) {
            val displayablePath = sourceDir.displayablePath + "/$resolvedMangaDirName"
            logcat(LogPriority.ERROR) { "Failed to create manga download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        return Result.success(mangaDir)
    }

    /**
     * Returns the download directory for a source if it exists.
     *
     * @param source the source to query.
     */
    fun findSourceDir(source: Source, sourceDirName: String? = null): UniFile? {
        // KMK -->
        return if (source.isLocal()) {
            storageManager.getLocalSourceDirectory()
        } else {
            // KMK <--
            downloadsDir?.findFile(sourceDirName?.takeIf { it.isNotBlank() } ?: getSourceDirName(source))
        }
    }

    /**
     * Returns the download directory for a manga if it exists.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    fun findMangaDir(
        mangaTitle: String,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): UniFile? {
        val sourceDir = findSourceDir(source, sourceDirName)
        return sourceDir?.findFile(mangaDirName?.takeIf { it.isNotBlank() } ?: getMangaDirName(mangaTitle))
    }

    /**
     * Returns the download directory for a chapter if it exists.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    fun findChapterDir(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): UniFile? {
        val mangaDir = findMangaDir(mangaTitle, source, sourceDirName, mangaDirName)
        return getValidChapterDirNames(chapterName, chapterScanlator, chapterUrl).asSequence()
            .mapNotNull { mangaDir?.findFile(it) }
            .firstOrNull()
    }

    /**
     * Returns a list of downloaded directories for the chapters that exist.
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    fun findChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): Pair<UniFile?, List<UniFile>> {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, sourceDirName, mangaDirName)
            ?: return null to emptyList()
        return mangaDir to chapters.mapNotNull { chapter ->
            // KMK -->
            if (source.isLocal()) {
                val splitUrl = chapter.url.split('/', limit = 2)
                if (splitUrl.size < 2) {
                    null
                } else {
                    val (localMangaDirName, chapterDirName) = splitUrl
                    mangaDir.findFile(chapterDirName)
                        ?: storageManager.getLocalSourceDirectory()?.findFile(localMangaDirName)?.findFile(chapterDirName)
                }
            } else {
                // KMK <--
                getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).asSequence()
                    .mapNotNull { mangaDir.findFile(it) }
                    .firstOrNull()
            }
        }
    }

    suspend fun findDownloadedChapterIds(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): Set<Long> = withContext(Dispatchers.IO) {
        val mangaDir = findMangaDir(manga.ogTitle, source, sourceDirName, mangaDirName) ?: return@withContext emptySet()
        findChapterDirs(chapters, mangaDir).keys
    }

    private suspend fun findChapterDirs(chapters: List<Chapter>, mangaDir: UniFile): Map<Long, UniFile> {
        val isDocumentTree = runCatching { mangaDir.uri?.scheme }.getOrNull() == ContentResolver.SCHEME_CONTENT
        if (isDocumentTree && chapters.size >= LIST_CHAPTER_DIRS_MIN_CHAPTERS) {
            val chapterDirs = mangaDir.listFiles().orEmpty()
                .filter { it.name != null }
                .associateByTo(sortedMapOf(String.CASE_INSENSITIVE_ORDER)) { it.name!! }
            return chapters
                .mapNotNull { chapter -> chapter.findDir { chapterDirs[it] }?.let { chapter.id to it } }
                .toMap()
        }
        return coroutineScope {
            chapters
                .map { chapter ->
                    async(chapterDirLookupDispatcher) { chapter.findDir(mangaDir::findFile)?.let { chapter.id to it } }
                }
                .awaitAll()
                .filterNotNull()
                .toMap()
        }
    }

    private fun Chapter.findDir(find: (String) -> UniFile?): UniFile? {
        return getValidChapterDirNames(name, scanlator, url).firstNotNullOfOrNull(find)
    }

    // SY -->
    /**
     * Returns a list of all files in manga directory
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    fun findUnmatchedChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
        queuedChapters: () -> List<Chapter>,
    ): List<UniFile> {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, sourceDirName, mangaDirName)
            ?: return emptyList()
        val files = mangaDir.listFiles()?.asList() ?: return emptyList()
        val queuedTempNames = queuedChapters()
            .map { getChapterDirName(it.name, it.scanlator, it.url) }
            .flatMap { listOf("$it${Downloader.TMP_DIR_SUFFIX}", "$it.cbz${Downloader.TMP_DIR_SUFFIX}") }
            .toHashSet()

        return files.filter { file ->
            val fileName = file.name ?: return@filter false
            if (fileName.endsWith(Downloader.TMP_DIR_SUFFIX)) {
                return@filter fileName !in queuedTempNames
            }
            chapters.find { chp ->
                getValidChapterDirNames(chp.name, chp.scanlator, chp.url)
                    .any { dir -> fileName.equals(dir, ignoreCase = true) }
            } == null
        }
    }
    // SY <--

    /**
     * Returns the download directory name for a source.
     *
     * @param source the source to query.
     */
    fun getSourceDirName(source: Source): String {
        return DiskUtil.buildValidFilename(
            source.displayName,
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames().get(),
        )
    }

    /**
     * Returns the download directory name for a manga.
     *
     * @param mangaTitle the title of the manga to query.
     */
    fun getMangaDirName(mangaTitle: String): String {
        return DiskUtil.buildValidFilename(
            mangaTitle,
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames().get(),
        )
    }

    /**
     * Returns the chapter directory name for a chapter.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query.
     * @param chapterUrl url of the chapter to query.
     */
    fun getChapterDirName(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        disallowNonAsciiFilenames: Boolean = libraryPreferences.disallowNonAsciiFilenames().get(),
        // SY -->
        includeChapterUrlHash: Boolean = downloadPreferences.includeChapterUrlHash().get(),
        // SY <--
    ): String {
        var dirName = sanitizeChapterName(chapterName)
        if (!chapterScanlator.isNullOrBlank()) {
            dirName = chapterScanlator + "_" + dirName
        }
        // Subtract 7 bytes for hash and underscore, 4 bytes for .cbz
        dirName = DiskUtil.buildValidFilename(dirName, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAsciiFilenames)
        /* SY --> */ if (includeChapterUrlHash) /* SY <-- */ dirName += "_" + md5(chapterUrl).take(6)
        return dirName
    }

    /**
     * Returns list of names that might have been previously used as
     * the directory name for a chapter.
     * Add to this list if naming pattern ever changes.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query.
     * @param chapterUrl url of the chapter to query.
     */
    private fun getLegacyChapterDirNames(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
    ): List<String> {
        val sanitizedChapterName = sanitizeChapterName(chapterName)
        val chapterNameV1 = DiskUtil.buildValidFilename(
            when {
                !chapterScanlator.isNullOrBlank() -> "${chapterScanlator}_$sanitizedChapterName"
                else -> sanitizedChapterName
            },
        )

        // Get the filename that would be generated if the user were
        // using the other value for the disallow non-ASCII or non-hash
        // filenames setting. This ensures that chapters downloaded
        // before the user changed the setting can still be found.
        val otherChapterDirName =
            getChapterDirName(
                chapterName,
                chapterScanlator,
                chapterUrl,
                !libraryPreferences.disallowNonAsciiFilenames().get(),
                // SY -->
                !downloadPreferences.includeChapterUrlHash().get(),
                // SY <--
            )

        return buildList(3) {
            // Chapter name without hash (unable to handle duplicate
            // chapter names)
            add(chapterNameV1)
            add(otherChapterDirName)
            dev.errnolink.tsuzuki.data.download.NekoDownloadNames.chapterDirName(chapterName, chapterUrl)?.let(::add)
        }
    }

    /**
     * Return the new name for the chapter (in case it's empty or blank)
     *
     * @param chapterName the name of the chapter
     */
    private fun sanitizeChapterName(chapterName: String): String {
        return chapterName.ifBlank {
            "Chapter"
        }
    }

    fun isChapterDirNameChanged(oldChapter: Chapter, newChapter: Chapter): Boolean {
        return getChapterDirName(oldChapter.name, oldChapter.scanlator, oldChapter.url) !=
            getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
    }

    /**
     * Returns valid downloaded chapter directory names.
     *
     * @param chapterName the name of the chapter.
     * @param chapterScanlator the scanlator group for the chapter, if any.
     * @param chapterUrl the unique URL of the chapter.
     */
    fun getValidChapterDirNames(chapterName: String, chapterScanlator: String?, chapterUrl: String): List<String> {
        val chapterDirName = getChapterDirName(chapterName, chapterScanlator, chapterUrl)
        val legacyChapterDirNames = getLegacyChapterDirNames(chapterName, chapterScanlator, chapterUrl)

        return buildList {
            // Folder of images
            add(chapterDirName)
            // Archived chapters
            add("$chapterDirName.cbz")

            // any legacy names
            legacyChapterDirNames.forEach {
                add(it)
                add("$it.cbz")
            }
        }
    }
}

private const val LIST_CHAPTER_DIRS_MIN_CHAPTERS = 50

private const val CHAPTER_DIR_LOOKUP_PARALLELISM = 8

private val chapterDirLookupDispatcher = Dispatchers.IO.limitedParallelism(CHAPTER_DIR_LOOKUP_PARALLELISM)
