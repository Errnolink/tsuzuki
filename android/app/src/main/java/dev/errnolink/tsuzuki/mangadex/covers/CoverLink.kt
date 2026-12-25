package dev.errnolink.tsuzuki.mangadex.covers

import android.app.Application
import dev.errnolink.tsuzuki.mangadex.MangaMappings
import dev.errnolink.tsuzuki.mangadex.resolveMangaDex
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.handlers.languageOfOrigin
import exh.md.utils.MdLang
import exh.md.utils.MdUtil
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * The MangaDex title whose covers a title can have.
 *
 * @property language that of the title's chapters.
 * @property reads whether the title itself comes from MangaDex, wholly or in part, so that its cover can follow it.
 */
class CoverLink(val id: String, val source: MangaDex, val language: String?, val original: String?, val reads: Boolean)

/** Finds it from the title itself, its merged parts, or the trackers it is linked with. Asks nobody. */
internal suspend fun coverLink(manga: Manga): CoverLink? {
    val sources = Injekt.get<SourceManager>()
    resolveMangaDex(manga.id)?.let { (title, source) ->
        return CoverLink(MdUtil.getMangaId(title.url), source, MdLang.fromExt(source.lang)?.lang, languageOfOrigin(title.id), reads = true)
    }
    val source = MdUtil.getEnabledMangaDex(sourceManager = sources) ?: return null
    val id = linkedId(manga.id) ?: return null
    val language = sources.get(manga.source)?.lang?.let { MdLang.fromExt(it) } ?: MdLang.fromExt(source.lang)
    return CoverLink(id, source, language?.lang, original = null, reads = false)
}

private suspend fun linkedId(mangaId: Long): String? {
    val trackers = Injekt.get<TrackerManager>()
    val tracks = Injekt.get<GetTracks>().await(mangaId)
    tracks.firstOrNull { it.trackerId == trackers.mdList.id }?.let { track ->
        MdUtil.getMangaId(track.remoteUrl).takeIf { it.length == UuidLength }?.let { return it }
    }
    val services = mapOf(trackers.aniList.id to "al", trackers.myAnimeList.id to "mal", trackers.mangaUpdates.id to "mu_new")
    return tracks.firstNotNullOfOrNull { track ->
        services[track.trackerId]?.let { MangaMappings.get(Injekt.get<Application>()).getMangadexUUID(track.remoteId.toString(), it) }
    }
}

private const val UuidLength = 36
