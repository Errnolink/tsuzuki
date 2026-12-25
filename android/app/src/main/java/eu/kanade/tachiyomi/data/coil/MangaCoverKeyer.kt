package eu.kanade.tachiyomi.data.coil

import coil3.getOrDefault
import coil3.key.Keyer
import coil3.request.Options
import eu.kanade.tachiyomi.data.cache.CoverCache
import exh.md.utils.MangaDexCoverQuality
import tachiyomi.domain.manga.model.MangaCover
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.domain.manga.model.Manga as DomainManga

class MangaKeyer(
    private val coverCache: CoverCache = Injekt.get(),
    private val coverQualityProvider: () -> MangaDexCoverQuality = MangaCoverFetcher::currentCoverQuality,
) : Keyer<DomainManga> {
    override fun key(data: DomainManga, options: Options): String {
        return buildCoverKey(
            mangaId = data.id,
            url = data.thumbnailUrl,
            lastModified = data.coverLastModified,
            options = options,
            coverCache = coverCache,
            coverQuality = coverQualityProvider(),
        )
    }
}

class MangaCoverKeyer(
    private val coverCache: CoverCache = Injekt.get(),
    private val coverQualityProvider: () -> MangaDexCoverQuality = MangaCoverFetcher::currentCoverQuality,
) : Keyer<MangaCover> {
    override fun key(data: MangaCover, options: Options): String {
        return buildCoverKey(
            mangaId = data.mangaId,
            url = data.url,
            lastModified = data.lastModified,
            options = options,
            coverCache = coverCache,
            coverQuality = coverQualityProvider(),
        )
    }
}

private fun buildCoverKey(
    mangaId: Long,
    url: String?,
    lastModified: Long,
    options: Options,
    coverCache: CoverCache,
    coverQuality: MangaDexCoverQuality,
): String {
    val effective = MangaCoverFetcher.getEffectiveUrl(url, options, coverQuality) ?: url
    val useCustomCover = options.extras.getOrDefault(MangaCoverFetcher.USE_CUSTOM_COVER_KEY)
    return if (useCustomCover) {
        val customVersion = coverCache.customCoverVersion(mangaId)
        "c:$mangaId;$customVersion;$effective;$lastModified"
    } else {
        "u:$effective;$lastModified"
    }
}
