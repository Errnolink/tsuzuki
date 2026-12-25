// Adapted from Neko (https://github.com/nekomangaorg/Neko), Apache License 2.0. Modified for Tsuzuki.
package exh.md.handlers

import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.mangadex.covers.ChapterVolume
import dev.errnolink.tsuzuki.mangadex.covers.CoverChoice
import dev.errnolink.tsuzuki.mangadex.covers.CoverTrail
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.MangaDexPreferences
import exh.md.utils.MdCoverVariantUtil
import exh.md.utils.MdLang
import exh.md.utils.MdUtil
import exh.metadata.metadata.MangaDexSearchMetadata
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Lets the cover of a title follow the volume being read. A cover set by hand always stays. */
class MangaDexDynamicCovers(
    private val chapters: ChapterRepository = Injekt.get(),
    private val titles: MangaRepository = Injekt.get(),
    private val merges: MangaMergeRepository = Injekt.get(),
    private val sources: SourceManager = Injekt.get(),
    private val preferences: MangaDexPreferences = MangaDexPreferences(),
    private val artwork: Artwork = StoredArtwork,
    private val setByHand: (Manga) -> Boolean = { it.hasCustomCover() },
    private val originalLanguage: suspend (Long) -> String? = ::languageOfOrigin,
    private val now: () -> Long = System::currentTimeMillis,
    private val refresh: suspend (Manga) -> Unit = { manga ->
        Injekt.get<UpdateMangaFromRemote>()(manga, fetchDetails = true, fetchChapters = false).getOrThrow()
    },
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {
    /** What is known about a title's volumes and covers, and how to ask for the covers. */
    interface Artwork {
        fun chapters(id: String): List<ChapterVolume>
        /** The volume and the language of a chapter, null when it isn't in the stored list. */
        fun chapter(id: String, chapterId: String): Pair<String?, String>?
        fun covers(id: String): List<MangaDexArtwork>
        /** When the covers were saved, null when they never were. */
        fun coversSavedAt(id: String): Long?
        suspend fun fetchCovers(id: String, source: MangaDex): List<MangaDexArtwork>
    }

    private class Dex(val manga: Manga, val source: MangaDex) {
        val id = MdUtil.getMangaId(manga.url)
    }

    private val mutex = Mutex()

    /** The last chapter that was dealt with, so turning its pages does nothing more. */
    private val settled = mutableMapOf<Long, Long>()

    /** [read] are the chapters of [title] whose progress changed. */
    suspend fun follow(title: Manga, read: List<Chapter>) {
        if (!preferences.dynamicCovers().get()) return
        val chapter = read.filter { it.read || it.lastPageRead > 0 }.maxByOrNull { it.chapterNumber } ?: return
        mutex.withLock {
            if (settled[title.id] == chapter.id) return
            val parents = if (title.source == MERGED_SOURCE_ID) {
                emptyList()
            } else {
                merges.getMergedManga().filter { parent -> merges.getReferencesById(parent.id).any { it.mangaId == title.id } }
            }
            (listOf(title) + parents).forEach { followIn(it, chapter) }
            settled[title.id] = chapter.id
        }
    }

    /** Follows the furthest chapter read so far, for a title whose cover starts to follow now. */
    suspend fun followNow(mangaId: Long) {
        val title = titles.getMangaById(mangaId)
        mutex.withLock { settled.remove(mangaId) }
        val read = if (isMergeUseEnabled() && mergeOriginRepository?.isConverted(mangaId) == true) {
            mergeOriginRepository.getChaptersByConvertedMangaId(mangaId, applyFilter = false)
        } else {
            members(title).flatMap { chapters.getChapterByMangaId(it.id) }
        }
        follow(title, read)
    }

    private suspend fun members(title: Manga): List<Manga> =
        if (title.source == MERGED_SOURCE_ID) merges.getMergedMangaById(title.id) else listOf(title)

    private suspend fun followIn(target: Manga, chapter: Chapter) {
        if (!target.favorite || isSetByHand(target)) return
        if (isMergeUseEnabled() && mergeOriginRepository != null) {
            val origins = mergeOriginRepository.getActiveOrigins(target.id)
            if (origins.isNotEmpty()) {
                val (dexOrigin, dexSource) = origins.firstNotNullOfOrNull { origin ->
                    sources.get(origin.source)?.getMainSource<MangaDex>()?.let { origin to it }
                } ?: return
                val dex = Dex(dexOrigin.asOriginManga(target), dexSource)
                val allChapters = mergeOriginRepository.getChaptersByConvertedMangaId(target.id, applyFilter = false)
                val dexChapters = allChapters.filter { it.originId == dexOrigin.id }

                val number = chapter.chapterNumber.takeIf { it >= 0 }
                    ?: numberBefore(chapter, allChapters.filter { it.originId == chapter.originId })
                val trail = preferences.coverTrail(target.id)
                if (number != null) {
                    val numbered = allChapters.filter { it.chapterNumber >= 0 }
                    val goesOn = CoverChoice.goesOn(
                        trail,
                        number,
                        numbered.map { it.chapterNumber },
                        laterRead = numbered.any { it.read && it.chapterNumber > number },
                    )
                    preferences.setCoverTrail(target.id, trail.copy(number = number, goingOn = goesOn))
                    if (!goesOn) return
                }

                val isDex = chapter.originId == dexOrigin.id
                val stored = if (isDex) artwork.chapter(dex.id, MdUtil.getChapterId(chapter.url)) else null
                val own = stored?.first ?: CoverChoice.volumeInName(chapter.name)
                val known = artwork.chapters(dex.id) +
                    dexChapters.filter { it.chapterNumber >= 0 }.map { ChapterVolume(it.chapterNumber, CoverChoice.volumeInName(it.name)) }
                val volume = CoverChoice.volume(own, number, known) ?: return
                val languages = listOf(stored?.second ?: MdLang.fromExt(dex.source.lang)?.lang, originalLanguage(target.id))
                val url = CoverChoice.cover(covers(dex, volume), volume, languages)?.url ?: return
                show(listOf(target), url)
                preferences.dynamicCoverUrl(dex.id).set(url)
                return
            }
        }
        val members = members(target)
        val dex = members.firstNotNullOfOrNull { member ->
            sources.get(member.source)?.getMainSource<MangaDex>()?.let { Dex(member, it) }
        } ?: return
        val all = (members + target).distinctBy { it.id }.associate { it.id to chapters.getChapterByMangaId(it.id) }
        val dexChapters = all[dex.manga.id].orEmpty()

        // A chapter without a number stands where the list has it.
        val number = chapter.chapterNumber.takeIf { it >= 0 }
            ?: numberBefore(chapter, all.values.firstOrNull { list -> list.any { it.url == chapter.url } }.orEmpty())
        val trail = preferences.coverTrail(target.id)
        if (number != null) {
            val numbered = all.values.flatten().filter { it.chapterNumber >= 0 }
            val goesOn = CoverChoice.goesOn(
                trail,
                number,
                numbered.map { it.chapterNumber },
                laterRead = numbered.any { it.read && it.chapterNumber > number },
            )
            preferences.setCoverTrail(target.id, trail.copy(number = number, goingOn = goesOn))
            if (!goesOn) return
        }

        val isDex = dexChapters.any { it.url == chapter.url }
        val stored = if (isDex) artwork.chapter(dex.id, MdUtil.getChapterId(chapter.url)) else null
        val own = stored?.first ?: CoverChoice.volumeInName(chapter.name)
        val known = artwork.chapters(dex.id) +
            dexChapters.filter { it.chapterNumber >= 0 }.map { ChapterVolume(it.chapterNumber, CoverChoice.volumeInName(it.name)) }
        val volume = CoverChoice.volume(own, number, known) ?: return
        val languages = listOf(stored?.second ?: MdLang.fromExt(dex.source.lang)?.lang, originalLanguage(dex.manga.id))
        val url = CoverChoice.cover(covers(dex, volume), volume, languages)?.url ?: return
        // The MangaDex title moves along, since a merged title takes its cover from it on a refresh.
        val moving = listOf(target, dex.manga).distinctBy { it.id }.filterNot(::isSetByHand)
        show(moving, url)
        if (moving.any { it.id == dex.manga.id }) preferences.dynamicCoverUrl(dex.id).set(url)
    }

    private fun numberBefore(chapter: Chapter, list: List<Chapter>): Double? =
        list.filter { it.sourceOrder > chapter.sourceOrder && it.chapterNumber >= 0 }.minByOrNull { it.sourceOrder }?.chapterNumber

    /** Asks MangaDex only for covers that aren't known, and for a volume newer than they are at most once a day. */
    private suspend fun covers(dex: Dex, volume: String): List<MangaDexArtwork> {
        val known = artwork.covers(dex.id)
        val savedAt = artwork.coversSavedAt(dex.id)
        val hasVolume = known.any { it.volume == volume || it.volume?.toDoubleOrNull().let { n -> n != null && n == volume.toDoubleOrNull() } }
        if (hasVolume || (savedAt != null && now() - savedAt < AskAgainAfterMillis)) return known
        return try {
            artwork.fetchCovers(dex.id, dex.source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not get the MangaDex covers" }
            // Without any, the next chapter tries again.
            known
        }
    }

    private suspend fun show(targets: List<Manga>, url: String) {
        val moved = targets.filter { it.ogThumbnailUrl != url }
        if (moved.isEmpty()) return
        val updates = moved.map { MangaUpdate(id = it.id, thumbnailUrl = url, coverLastModified = now()) }
        if (!titles.updateAll(updates)) return
        moved.forEach { manga ->
            val trail = preferences.coverTrail(manga.id)
            // Before the trail was kept, a title could already show a volume cover. That one is not its first cover.
            val first = manga.ogThumbnailUrl.takeUnless { it == preferences.dynamicCoverUrl(MdUtil.getMangaId(manga.url)).get() }
            preferences.setCoverTrail(
                manga.id,
                trail.copy(url = url, original = if (trail.url == null) first else trail.original),
            )
        }
    }

    /**
     * Gives the cover back that the title had before it followed the chapters.
     *
     * @return false when nothing remembers it, so that only the source knows.
     */
    suspend fun restore(mangaId: Long): Boolean {
        val title = titles.getMangaById(mangaId)
        return mutex.withLock {
            if (isMergeUseEnabled() && mergeOriginRepository != null) {
                mergeOriginRepository.getActiveOrigins(mangaId).forEach { origin ->
                    if (sources.get(origin.source)?.getMainSource<MangaDex>() != null) {
                        preferences.dynamicCoverUrl(MdUtil.getMangaId(origin.url)).delete()
                    }
                }
            }
            members(title).filter { it.id != title.id }.forEach { restoreOne(it) }
            restoreOne(title)
        }
    }

    private suspend fun restoreOne(manga: Manga): Boolean {
        settled.remove(manga.id)
        val trail = preferences.coverTrail(manga.id)
        val dynamic = preferences.dynamicCoverUrl(MdUtil.getMangaId(manga.url))
        val followed = trail.url ?: dynamic.get().takeIf { it.isNotBlank() && it == manga.ogThumbnailUrl }
        dynamic.delete()
        preferences.setCoverTrail(manga.id, null)
        if (followed == null) return true
        val original = trail.original ?: return false
        return titles.update(MangaUpdate(id = manga.id, thumbnailUrl = original, coverLastModified = now()))
    }

    /** Gives back the covers of all titles that followed their chapters, from the source where nothing remembers them. */
    suspend fun restoreAll() {
        // A title that followed before the trail was kept, and wasn't read since, is only known by the cover it shows.
        val convertedOrigins = if (isMergeUseEnabled() && mergeOriginRepository != null) {
            mergeOriginRepository.getAllActiveOriginsByMangaId()
        } else {
            emptyMap()
        }
        val untracked = titles.getFavorites().filter { manga ->
            val directMatch = sources.get(manga.source)?.getMainSource<MangaDex>() != null &&
                preferences.dynamicCoverUrl(MdUtil.getMangaId(manga.url)).get().let { it.isNotBlank() && it == manga.ogThumbnailUrl }
            val originMatch = convertedOrigins[manga.id].orEmpty().any { origin ->
                sources.get(origin.source)?.getMainSource<MangaDex>() != null &&
                    preferences.dynamicCoverUrl(MdUtil.getMangaId(origin.url)).get().let { it.isNotBlank() && it == manga.ogThumbnailUrl }
            }
            directMatch || originMatch
        }.map { it.id }
        (preferences.titlesWithCoverTrail().get().mapNotNull(String::toLongOrNull) + untracked).distinct().forEach { id ->
            try {
                if (!restore(id)) refresh(titles.getMangaById(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not give a cover back" }
            }
        }
    }

    fun isSetByHand(manga: Manga): Boolean = preferences.manualCover(manga.id).get() ||
        manga.thumbnailUrl != manga.ogThumbnailUrl ||
        setByHand(manga)

    companion object {
        private const val AskAgainAfterMillis = 24 * 60 * 60 * 1000L

        val shared: MangaDexDynamicCovers get() = Injekt.get()

        /** The cover a merged title follows to, which its own refresh doesn't know about. */
        fun followed(mangaId: Long, preferences: MangaDexPreferences = MangaDexPreferences()): String? =
            if (preferences.dynamicCovers().get()) preferences.coverTrail(mangaId).url else null
    }
}

/** The language MangaDex says the title was first published in. */
internal suspend fun languageOfOrigin(mangaId: Long): String? =
    Injekt.get<GetFlatMetadataById>().await(mangaId)?.raise(MangaDexSearchMetadata::class)?.langFlag

private object StoredArtwork : MangaDexDynamicCovers.Artwork {
    override fun chapters(id: String) = MangaDexArtworkStore.chapters(id).mapNotNull { chapter ->
        chapter.attributes.chapter?.toDoubleOrNull()?.let { ChapterVolume(it, chapter.attributes.volume) }
    }

    override fun chapter(id: String, chapterId: String) =
        MangaDexArtworkStore.chapters(id).firstOrNull { it.id == chapterId }?.attributes?.let { it.volume to it.translatedLanguage }

    override fun covers(id: String) = MangaDexArtworkStore.covers(id)
    override fun coversSavedAt(id: String) = MangaDexArtworkStore.coversSavedAt(id)
    override suspend fun fetchCovers(id: String, source: MangaDex) = MangaDexFeatures(source).covers(id)
}
