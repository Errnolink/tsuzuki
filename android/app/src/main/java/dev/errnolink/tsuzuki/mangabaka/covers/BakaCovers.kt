package dev.errnolink.tsuzuki.mangabaka.covers

import eu.kanade.tachiyomi.data.track.TrackerManager
import exh.md.MangaDexPreferences
import exh.source.isEhBasedManga
import exh.util.isLewd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What came of looking for a title at MangaBaka. */
sealed interface BakaFind {
    /** It is this one. */
    data class Known(val series: BakaSeries, val byHand: Boolean) : BakaFind

    /** It may be one of these; only the reader can tell. */
    data class Ask(val candidates: List<BakaSeries>) : BakaFind

    /** The reader said that it was none of those found. */
    data object Declined : BakaFind
    data object Nothing : BakaFind
}

/** Covers for the titles MangaDex doesn't have. It asks only when the reader looks at a cover. */
class BakaCovers(
    private val api: MangaBaka = MangaBaka.shared,
    private val store: BakaStore = BakaStore(),
    private val links: suspend (Manga) -> List<String> = ::trackerLinks,
    private val ratings: (Manga) -> Set<String> = ::ratingsFor,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun find(manga: Manga): BakaFind {
        val links = links(manga)
        val kept = store.answer(manga.id)
        // Without the link it came from, a series is no longer certain.
        val holds = kept?.takeIf { it.byHand || it.links == links }
        if (holds != null && holds.links == links) return holds.found()
        val several = mutableListOf<BakaSeries>()
        try {
            for (link in links) {
                val series = api.linked(link)
                series.singleOrNull()?.let { return keep(manga, BakaAnswer(it, links, byHand = false)) }
                several += series
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return holds?.found() ?: throw e
        }
        if (holds != null) return keep(manga, holds.copy(links = links))
        if (several.isNotEmpty()) return BakaFind.Ask(several.distinctBy { it.id })
        // A gallery is no series, and the search would only find others of a like name.
        if (manga.isEhBasedManga()) return BakaFind.Nothing
        for (title in listOf(manga.title, manga.ogTitle).filter { it.isNotBlank() }.distinct()) {
            api.search(title, ratings(manga)).takeIf { it.isNotEmpty() }?.let { return BakaFind.Ask(it) }
        }
        return BakaFind.Nothing
    }

    /** The reader's own word, null for none of those found. */
    suspend fun confirm(manga: Manga, series: BakaSeries?) = keep(manga, BakaAnswer(series, links(manga), byHand = true))

    /** So that the reader is asked again. */
    fun forget(manga: Manga) = store.forget(manga.id)

    suspend fun picture(url: String) = api.picture(url)

    private fun keep(manga: Manga, answer: BakaAnswer): BakaFind { store.keep(manga.id, answer); return answer.found() }
    private fun BakaAnswer.found() = series?.let { BakaFind.Known(it, byHand) } ?: BakaFind.Declined

    /**
     * The covers of a [series]: at once what was saved, then what is new. A long list comes in two parts, first the
     * languages that [wanted] picks from all it has, then the others, so that nothing on view moves.
     */
    fun covers(manga: Manga, series: BakaSeries, wanted: (List<String>) -> List<String>): Flow<List<BakaCover>> = flow {
        val allowed = ratings(manga) + setOfNotNull(series.rating)
        fun List<BakaCover>.fit() = filter { it.rating == null || it.rating in allowed }.distinctBy { it.id }
        val saved = store.covers(series.id)
        if (saved != null) {
            emit(saved.covers.fit())
            if (saved.complete && now() - store.savedAt(series.id) < AskAgainAfterMillis) return@flow
        }
        val start = api.covers(series.id, page = 1)
        val all = if (!start.hasNext) {
            start.covers
        } else {
            val first = wanted(start.languages)
            val mine = if (first.isEmpty()) emptyList() else all(series.id, languages = first)
            if (mine.isNotEmpty() && saved?.complete != true) {
                store.save(series.id, SavedCovers(mine, complete = false))
                emit(mine.fit())
            }
            mine + all(series.id, except = first)
        }
        store.save(series.id, SavedCovers(all, complete = true))
        emit(all.fit())
    }

    private suspend fun all(series: Long, languages: List<String> = emptyList(), except: List<String> = emptyList()): List<BakaCover> = buildList {
        var page = 1
        do {
            val next = api.covers(series, page, languages, except)
            addAll(next.covers)
        } while (next.hasNext && ++page <= MostPages)
    }

    private companion object {
        const val AskAgainAfterMillis = 24 * 60 * 60 * 1000L

        /** As far as MangaBaka lets anyone turn the pages. */
        const val MostPages = 240
    }
}

private suspend fun trackerLinks(manga: Manga): List<String> = bakaLinks(Injekt.get<GetTracks>().await(manga.id), Injekt.get())

/** The links MangaBaka can look up, each as its name there and the number. */
internal fun bakaLinks(tracks: List<Track>, trackers: TrackerManager): List<String> {
    val services = listOf(
        TrackerManager.MANGABAKA to MangaBaka.Own,
        trackers.aniList.id to "anilist",
        trackers.myAnimeList.id to "my-anime-list",
        trackers.kitsu.id to "kitsu",
        trackers.mangaUpdates.id to "manga-updates",
    )
    return services.mapNotNull { (tracker, name) ->
        tracks.firstOrNull { it.trackerId == tracker && it.remoteId > 0 }?.let { track ->
            // MangaUpdates writes its numbers with letters in its addresses, and so does MangaBaka.
            "$name/${if (name == "manga-updates") track.remoteId.toString(36) else track.remoteId.toString()}"
        }
    }
}

/** What the reader lets MangaDex show, and everything for a title that is for adults itself. */
private fun ratingsFor(manga: Manga): Set<String> =
    if (manga.isLewd()) setOf("safe", "suggestive", "erotica", "pornographic") else MangaDexPreferences().visibleRatings().get().ifEmpty { setOf("safe") }
