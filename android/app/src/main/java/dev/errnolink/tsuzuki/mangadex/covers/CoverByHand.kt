package dev.errnolink.tsuzuki.mangadex.covers

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.util.editCover
import exh.md.MangaDexPreferences
import exh.md.handlers.MangaDexDynamicCovers
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.image.LocalCoverManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.InputStream

/** Covers the reader chooses. A chosen cover is a file beside the title, which no refresh touches. */
class CoverByHand(
    private val files: CoverCache = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val localCovers: () -> LocalCoverManager = { Injekt.get() },
    private val preferences: MangaDexPreferences = MangaDexPreferences(),
    private val following: MangaDexDynamicCovers = MangaDexDynamicCovers.shared,
    private val typedCovers: () -> Pair<GetCustomMangaInfo, SetCustomMangaInfo> = { Injekt.get<GetCustomMangaInfo>() to Injekt.get<SetCustomMangaInfo>() },
    private val refresh: suspend (Manga) -> Unit = { manga ->
        Injekt.get<UpdateMangaFromRemote>()(manga, fetchDetails = true, fetchChapters = false).getOrThrow()
    },
) {
    /** [url] is where the picture is from, null for a picture of the reader's own. */
    suspend fun set(manga: Manga, picture: InputStream, url: String?) {
        manga.editCover(localCovers(), picture, updateManga, files)
        // From here on the file says that the cover was chosen.
        preferences.manualCover(manga.id).delete()
        if (url == null) preferences.chosenCover(manga.id).delete() else preferences.chosenCover(manga.id).set("$url $Mark${mark(manga.id)}")
    }

    /** The address of the cover chosen in the gallery, unless it was replaced elsewhere since. */
    fun chosen(mangaId: Long): String? = preferences.chosenCover(mangaId).get()
        .takeIf { it.endsWith(" $Mark${mark(mangaId)}") }?.substringBefore(' ')

    private fun mark(mangaId: Long): String = files.getCustomCoverFile(mangaId).let { "${it.lastModified()}-${it.length()}" }

    /** Whether the title shows another cover than its source gives it. */
    fun changed(manga: Manga): Boolean = manga.hasCustomCover(files) || preferences.coverTrail(manga.id).url != null

    /** Back to the cover of the source, which then stays, even while other titles' covers follow their chapters. */
    suspend fun restore(manga: Manga) {
        files.deleteCustomCover(manga.id)
        preferences.chosenCover(manga.id).delete()
        if (preferences.dynamicCovers().get()) preferences.manualCover(manga.id).set(true) else preferences.manualCover(manga.id).delete()
        val known = following.restore(manga.id)
        updateManga.awaitUpdateCoverLastModified(manga.id)
        if (!known) refresh(manga)
    }

    /** Whether this title's cover follows its chapters. A cover set by hand stays instead. */
    fun follows(manga: Manga): Boolean = preferences.dynamicCovers().get() && !following.isSetByHand(manga)

    /**
     * Lets this title's cover follow its chapters, from the one the reader got to. That is the one setting for all titles,
     * switched on. A cover that was set by hand here gives way, as it does to any other cover that is chosen.
     */
    suspend fun follow(manga: Manga) {
        preferences.dynamicCovers().set(true)
        preferences.manualCover(manga.id).delete()
        preferences.chosenCover(manga.id).delete()
        typedCovers().first.get(manga.id)?.takeIf { it.thumbnailUrl != null }?.let { typedCovers().second.set(it.copy(thumbnailUrl = null)) }
        if (manga.hasCustomCover(files)) {
            files.deleteCustomCover(manga.id)
            updateManga.awaitUpdateCoverLastModified(manga.id)
        }
        following.followNow(manga.id)
    }

    private companion object {
        const val Mark = "file:"
    }
}
