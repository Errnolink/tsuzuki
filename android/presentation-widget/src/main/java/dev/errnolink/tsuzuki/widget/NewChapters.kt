package dev.errnolink.tsuzuki.widget

import eu.kanade.tachiyomi.core.security.SecurityPreferences
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** One pinned title with something new. [chapterId] is the first of the new chapters to read. */
data class NewChapterTitle(
    val mangaId: Long,
    val title: String,
    val cover: MangaCover,
    val chapterId: Long,
    val chapterName: String,
    /** Below zero when the chapter has none. */
    val chapterNumber: Double,
    val count: Int,
    val arrivedAt: Long,
)

/** What one widget draws. Without titles it draws nothing; [locked] keeps what is new to itself. */
data class NewChapterWidgetState(
    val background: WidgetBackground = WidgetBackground.Opaque,
    val locked: Boolean = false,
    val titles: List<NewChapterTitle> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class NewChapters(
    private val store: NewChapterWidgetStore = NewChapterWidgetStore(Injekt.get()),
    private val getManga: GetManga = Injekt.get(),
    private val getMangaWithChapters: GetMangaWithChapters = Injekt.get(),
    private val getMergedChapters: GetMergedChaptersByMangaId = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val securityPreferences: SecurityPreferences = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {
    /** Follows the database, the lock and the setup, and emits only when the picture of this widget changes. */
    fun subscribe(widgetId: Int): Flow<NewChapterWidgetState> = store.changes()
        .map { it[widgetId] }
        .distinctUntilChanged()
        .flatMapLatest { config ->
            if (config == null || config.titles.isEmpty()) return@flatMapLatest flowOf(NewChapterWidgetState())
            combine(
                combine(config.titles.map(::subscribe)) { titles -> titles.filterNotNull().sortedByDescending { it.arrivedAt } },
                securityPreferences.useAuthenticator().changes(),
            ) { titles, locked -> NewChapterWidgetState(config.background, locked, titles) }
        }
        .distinctUntilChanged()

    private fun subscribe(pin: PinnedTitle): Flow<NewChapterTitle?> = flow {
        var failures = 0
        var answered = false
        emitAll(
            read(pin).onEach {
                failures = 0
                answered = true
            }.retryWhen { cause, _ ->
                // One error of the database must not end the updates of a title. The others don't wait for it.
                val pause = RetryPauses.getOrNull(failures++) ?: return@retryWhen false
                logcat(LogPriority.WARN, cause) { "Pinned title ${pin.mangaId} is read again" }
                if (!answered) emit(null)
                answered = true
                delay(pause)
                true
            },
        )
    }.distinctUntilChanged().catch {
        // The row is gone: a title that left the library and was then cleared from the database.
        logcat(LogPriority.WARN, it) { "Pinned title ${pin.mangaId} cannot be read" }
        emit(null)
    }

    private fun read(pin: PinnedTitle): Flow<NewChapterTitle?> = flow {
        val resolvedId = if (MergeUseSwitch.enabled) {
            mergeOriginRepository?.currentMangaId(pin.mangaId) ?: pin.mangaId
        } else {
            pin.mangaId
        }
        if (resolvedId != pin.mangaId) {
            store.rewriteMangaId(pin.mangaId, resolvedId)
        }
        val merged = getManga.await(resolvedId)?.source == MERGED_SOURCE_ID ||
            (MergeUseSwitch.enabled && mergeOriginRepository?.isConverted(resolvedId) == true)
        val chapters = if (merged) {
            getManga.subscribe(resolvedId).combine(getMergedChapters.subscribe(resolvedId, applyFilter = true), ::Pair)
        } else {
            getMangaWithChapters.subscribe(resolvedId, applyFilter = true)
        }
        emitAll(
            combine(
                chapters,
                getCategories.subscribe(resolvedId),
                libraryPreferences.showHiddenCategories().changes(),
            ) { (manga, list), categories, showHidden ->
                newChaptersOf(manga, list, pin.since).takeIf { categories.showInLibrary(showHidden) }
            },
        )
    }

    private companion object {
        val RetryPauses = listOf(1.seconds, 10.seconds, 1.minutes)
    }
}

/** The library leaves out a title when every category it is in is hidden. */
fun Collection<Category>.showInLibrary(showHidden: Boolean): Boolean = showHidden || isEmpty() || any { !it.hidden }

/**
 * New is unread and here since [since]. Several versions of one chapter that arrived count once, and reading any of
 * them is enough. An older chapter with the same number says nothing: a new season may count from 1 again.
 */
internal fun newChaptersOf(manga: Manga, chapters: List<Chapter>, since: Long): NewChapterTitle? {
    if (!manga.favorite) return null
    val unread = chapters.filter { it.dateFetch >= since }
        .sortedWith(getChapterSort(manga, sortDescending = false))
        .groupBy { if (it.isRecognizedNumber) it.chapterNumber else "id ${it.id}" }
        .values.filter { versions -> versions.none(Chapter::read) }
    val first = unread.firstOrNull()?.first() ?: return null
    return NewChapterTitle(
        mangaId = manga.id,
        title = manga.title,
        cover = manga.asMangaCover(),
        chapterId = first.id,
        chapterName = first.name,
        chapterNumber = first.chapterNumber,
        count = unread.size,
        arrivedAt = unread.maxOf { versions -> versions.maxOf(Chapter::dateFetch) },
    )
}
