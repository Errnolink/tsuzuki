package dev.errnolink.tsuzuki.ui.linkcard

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.errnolink.tsuzuki.data.download.downloadedIn
import dev.errnolink.tsuzuki.data.download.downloadedInOrigins
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.extension.EhSite
import dev.errnolink.tsuzuki.extension.gallerySources
import dev.errnolink.tsuzuki.mangadex.MangaDexIntents
import dev.errnolink.tsuzuki.mangadex.MangaMappings
import dev.errnolink.tsuzuki.ui.details.DetailsEarlyState
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.isOnline
import exh.md.utils.MdUtil
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Why a link shows no title, or not all of it. */
internal sealed interface LinkTrouble {
    /** No source of the reader opens links of this [host]. */
    data class NoSource(val host: String) : LinkTrouble

    /** The list that comes with the app does not name the title of a tracker's page. */
    data class Unmatched(val tracker: String) : LinkTrouble

    data class NotFound(val source: String) : LinkTrouble
    data object NoSuchChapter : LinkTrouble
    data class Missed(val reason: MissReason, val source: String) : LinkTrouble
}

@Immutable
internal data class LinkCardState(
    /** What the title page would show of the title now. Null until the link is understood. */
    val page: MangaScreenModel.State.Success? = null,
    /** The chapter that Read opens: the one of the link, or the next one. */
    val next: Chapter? = null,
    /** The link names a chapter. */
    val wantsChapter: Boolean = false,
    val trouble: LinkTrouble? = null,
    val ask: Ask? = null,
) {
    /** Author, cover and story are there. */
    val described get() = page?.manga?.initialized == true
    val chaptersKnown get() = page != null && !page.chaptersPending

    /** What the library button has to ask first, as on the title page. */
    sealed interface Ask {
        data class Duplicates(val manga: Manga, val found: List<MangaWithChapterCount>) : Ask
        data class Categories(val choice: ImmutableList<CheckboxState<Category>>) : Ask
    }
}

/**
 * The title behind a link. What the app knows already stands at once; only what is missing is asked for. Looking at
 * a title writes no history, no place and nothing into the library.
 */
internal class LinkCardModel(
    private val app: Application = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    private val getMangaWithChapters: GetMangaWithChapters = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId? = runCatching { Injekt.get<GetMergedChaptersByMangaId>() }.getOrNull(),
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
    /** Android has no Uri on a plain JVM, so a test names its own parser. */
    private val parseUri: (String) -> Uri = Uri::parse,
) : ViewModel() {
    private val shown = MutableStateFlow(LinkCardState())
    val state: StateFlow<LinkCardState> = shown.asStateFlow()

    var link: String? = null
        private set
    private var job: Job? = null

    /** What is asked of the library is still written when the card has gone. */
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Of two links the last one counts. */
    fun open(link: String) {
        if (link == this.link && shown.value.trouble == null) return
        this.link = link
        again()
    }

    fun again() {
        val link = link ?: return
        job?.cancel()
        shown.value = LinkCardState()
        job = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { load(link) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Refusal) {
                refuse(e.trouble)
            } catch (e: Throwable) {
                // Throwable: an extension can be missing a class of the app.
                logcat(LogPriority.ERROR, e) { "Link card failed" }
                refuse(LinkTrouble.Missed(MissReason.of(e, app.isOnline()), e.toString()))
            }
        }
    }

    private fun refuse(trouble: LinkTrouble) = shown.update { it.copy(trouble = trouble) }

    private class Refusal(val trouble: LinkTrouble) : Exception()

    private suspend fun load(link: String) = coroutineScope {
        val tracker = MangaDexIntents.trackerLink(link)
        val address = if (tracker == null) {
            link
        } else {
            val uuid = MangaMappings.get(app).getMangadexUUID(tracker.lookupId, tracker.service)
                ?: throw Refusal(LinkTrouble.Unmatched(tracker.serviceName))
            "https://mangadex.org/title/$uuid"
        }
        val uri = parseUri(address)
        val source = source(address) ?: throw Refusal(LinkTrouble.NoSource(parseUri(link).host.orEmpty().removePrefix("www.")))
        suspend fun <T> asked(block: suspend () -> T): T = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refusal) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Link card: ${source.name} failed" }
            val gone = generateSequence(e) { it.cause }.take(5).any { (it as? HttpException)?.code in setOf(404, 410) }
            throw Refusal(if (gone) LinkTrouble.NotFound(source.name) else LinkTrouble.Missed(MissReason.of(e, app.isOnline()), source.name))
        }

        val chapterUrl = asked { source.mapUrlToChapterUrl(uri) }
        val cleanChapter = chapterUrl?.let(source::cleanChapterUrl)
        val mangaUrl = asked {
            chapterUrl?.let { source.mapChapterUrlToMangaUrl(parseUri(it)) } ?: source.mapUrlToMangaUrl(uri)
        } ?: throw Refusal(LinkTrouble.NotFound(source.name))
        val cleanMangaUrl = source.cleanMangaUrl(mangaUrl)
        val liveOrigin = if (MergeUseSwitch.enabled) {
            mergeOriginRepository?.getLiveOriginByKey(source.id, cleanMangaUrl)
        } else {
            null
        }
        val manga = liveOrigin?.let { getManga.await(it.mangaId) }
            ?: networkToLocalManga(Manga.create().copy(source = source.id, url = cleanMangaUrl))
        val isConverted = MergeUseSwitch.enabled &&
            (liveOrigin != null || mergeOriginRepository?.isConverted(manga.id) == true)
        DetailsEarlyState.prime(manga)
        shown.update { it.copy(wantsChapter = cleanChapter != null) }

        suspend fun findTargetChapter(): Chapter? {
            if (cleanChapter == null) return null
            return if (isConverted && mergeOriginRepository != null) {
                val active = mergeOriginRepository.getChaptersByConvertedMangaId(manga.id, applyFilter = false)
                active.firstOrNull { it.url == cleanChapter && (liveOrigin == null || it.originId == liveOrigin.id) }
                    ?: active.firstOrNull { it.url == cleanChapter }
            } else {
                getChapter.await(cleanChapter, manga.id)
            }
        }

        val initialChapters = if (isConverted && getMergedChaptersByMangaId != null) {
            getMergedChaptersByMangaId.await(manga.id, applyFilter = true)
        } else {
            getMangaWithChapters.awaitChapters(manga.id, applyFilter = true)
        }
        val known = initialChapters.isNotEmpty() && (cleanChapter == null || findTargetChapter() != null)
        val pending = MutableStateFlow(!known)
        launch { follow(manga.id, cleanChapter, liveOrigin?.id, isConverted, pending) }

        // The gallery sites give both with one page; elsewhere the words need not wait for a long list of chapters.
        val together = EhSite.forHost(uri.host) != null
        suspend fun fetch(details: Boolean, chapters: Boolean) = asked {
            updateMangaFromRemote(getMangaWithChapters.awaitManga(manga.id), fetchDetails = details, fetchChapters = chapters).onFailure {
                // Words alone always end like this while the app holds no chapter.
                if (chapters || it !is NoChaptersException) throw it
            }
        }
        val details = !manga.initialized
        try {
            if (details && !known && !together) {
                fetch(details = true, chapters = false)
                fetch(details = false, chapters = true)
            } else if (details || !known) {
                fetch(details, !known)
            }
        } catch (e: Refusal) {
            // Without a single chapter there is nothing to read, but the title is there.
            val reason = (e.trouble as? LinkTrouble.Missed)?.reason
            refuse(e.trouble)
            if (reason == MissReason.NoChapters) pending.value = false
            return@coroutineScope
        }
        if (cleanChapter != null && findTargetChapter() == null) refuse(LinkTrouble.NoSuchChapter)
        pending.value = false
    }

    private suspend fun source(address: String): UrlImportableSource? {
        val uri = parseUri(address)
        fun fitting() = sourceManager.gallerySources(uri, sourcePreferences, intercept = true)
        Injekt.get<ExtensionManager>().isInitialized.first { it }
        withTimeoutOrNull(SourcesTimeoutMillis) {
            sourceManager.isInitialized.first { it }
        }
        // On a cold start the list can still be without the extensions here. Rather a moment longer than a wrong answer.
        withTimeoutOrNull(LateSourceMillis) { sourceManager.sources.first { fitting().isNotEmpty() } }
        val sources = fitting()
        if (sources.size > 1 && sources.first() is MangaDex) {
            val preferred = MdUtil.getEnabledMangaDex(sourcePreferences, sourceManager)
            sources.firstOrNull { it.id == preferred?.id }?.let { return it }
        }
        return sources.firstOrNull()
    }

    private suspend fun follow(
        mangaId: Long,
        chapterUrl: String?,
        targetOriginId: Long?,
        isConverted: Boolean,
        pending: StateFlow<Boolean>,
    ) {
        val loggedIn = Injekt.get<TrackerManager>().loggedInTrackers().mapTo(HashSet()) { it.id }
        val mangaAndChaptersFlow = if (isConverted && getMergedChaptersByMangaId != null) {
            getManga.subscribe(mangaId).combine(getMergedChaptersByMangaId.subscribe(mangaId, applyFilter = true), ::Pair)
        } else {
            getMangaWithChapters.subscribe(mangaId, applyFilter = true)
        }
        combine(
            mangaAndChaptersFlow,
            getHistory.subscribe(setOf(mangaId)),
            getTracks.subscribe(mangaId),
            pending,
        ) { (manga, chapters), history, tracks, waits ->
            val converted = if (isConverted) mergeOriginRepository?.getConvertedInfo(mangaId) else null
            val downloaded = if (converted != null) {
                downloadCache.downloadedInOrigins(chapters, manga, converted)
            } else {
                downloadCache.downloadedIn(chapters) { manga }
            }
            val page = MangaScreenModel.State.Success(
                manga = manga,
                source = sourceManager.getOrStub(manga.source),
                isFromSource = false,
                chapters = chapters.map {
                    ChapterList.Item(
                        chapter = it,
                        downloadState = if (it.id in downloaded) Download.State.DOWNLOADED else Download.State.NOT_DOWNLOADED,
                        downloadProgress = 0,
                        sourceName = null,
                        showScanlator = true,
                    )
                },
                availableScanlators = persistentSetOf(),
                excludedScanlators = persistentSetOf(),
                trackingCount = tracks.count { it.trackerId in loggedIn },
                hasLoggedInTrackers = loggedIn.isNotEmpty(),
                chaptersPending = waits,
                hideMissingChapters = libraryPreferences.hideMissingChapters().get(),
                meta = null,
                mergedData = null,
                showRecommendationsInOverflow = false,
                showMergeInOverflow = false,
                showMergeWithAnother = false,
                alwaysShowReadingProgress = false,
            )
            val next = if (chapterUrl != null) {
                if (isConverted && mergeOriginRepository != null) {
                    val active = mergeOriginRepository.getChaptersByConvertedMangaId(mangaId, applyFilter = false)
                    active.firstOrNull { it.url == chapterUrl && (targetOriginId == null || it.originId == targetOriginId) }
                        ?: active.firstOrNull { it.url == chapterUrl }
                } else {
                    getChapter.await(chapterUrl, mangaId)
                }
            } else {
                // The same choice as on the title page.
                val byId = page.processedChapters.associateBy { it.id }
                history.firstNotNullOfOrNull { byId[it.chapterId]?.chapter }?.takeUnless { it.read }
                    ?: page.chapters.getNextUnread(manga)
                    ?: page.processedChapters.lastOrNull()?.chapter
            }
            page.chapterListItems
            DetailsEarlyState.prime(manga)
            page to next
        }.collect { (page, next) -> shown.update { it.copy(page = page, next = next) } }
    }

    // The library button, by the rules of the title page.

    fun addToLibrary(checkDuplicates: Boolean = true) {
        val page = shown.value.page ?: return
        val manga = page.manga
        shown.update { it.copy(ask = null) }
        writes.launch {
            if (checkDuplicates) {
                val found = Injekt.get<GetDuplicateLibraryManga>()(manga)
                if (found.isNotEmpty()) {
                    shown.update { it.copy(ask = LinkCardState.Ask.Duplicates(manga, found)) }
                    return@launch
                }
            }
            val getCategories = Injekt.get<GetCategories>()
            val categories = getCategories.await().filterNot { it.isSystemCategory }
            val wished = libraryPreferences.defaultCategory().get().toLong()
            val category = categories.find { it.id == wished }
            if (category != null || wished == 0L || categories.isEmpty()) {
                if (!Injekt.get<UpdateManga>().awaitUpdateFavorite(manga.id, true)) return@launch
                Injekt.get<SetMangaCategories>().await(manga.id, listOfNotNull(category?.id))
            } else {
                val own = getCategories.await(manga.id).mapTo(HashSet()) { it.id }
                shown.update { it.copy(ask = LinkCardState.Ask.Categories(categories.mapAsCheckboxState { c -> c.id in own }.toImmutableList())) }
            }
            Injekt.get<AddTracks>().bindEnhancedTrackers(manga, page.source)
        }
    }

    fun addTo(categories: List<Long>) {
        val manga = shown.value.page?.manga ?: return
        shown.update { it.copy(ask = null) }
        writes.launch {
            Injekt.get<SetMangaCategories>().await(manga.id, categories)
            if (!manga.favorite) Injekt.get<UpdateManga>().awaitUpdateFavorite(manga.id, true)
        }
    }

    fun removeFromLibrary() {
        val manga = shown.value.page?.manga ?: return
        writes.launch {
            val updateManga = Injekt.get<UpdateManga>()
            if (updateManga.awaitUpdateFavorite(manga.id, false) && manga.removeCovers() != manga) updateManga.awaitUpdateCoverLastModified(manga.id)
        }
    }

    fun asked() = shown.update { it.copy(ask = null) }

    private companion object {
        const val SourcesTimeoutMillis = 10_000L
        const val LateSourceMillis = 4_000L
    }
}
