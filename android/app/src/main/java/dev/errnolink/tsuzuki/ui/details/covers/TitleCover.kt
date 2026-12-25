package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCover
import exh.md.handlers.MangaDexArtwork
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

internal enum class CoverKind { Volume, Season, Extra }

/**
 * One of a title's covers, wherever it comes from.
 *
 * @property url the whole picture, which is also what a chosen cover is known by.
 * @property volume what it is the cover of; its place in the row is [number].
 */
@Immutable
internal data class TitleCover(
    val id: String,
    val url: String,
    val thumbnailUrl: String,
    val volume: String?,
    val language: String?,
    val kind: CoverKind = if (volume.isNullOrBlank()) CoverKind.Extra else CoverKind.Volume,
    val number: Double? = volume?.toDoubleOrNull(),
    /** For the names of files. */
    val label: String = if (kind == CoverKind.Extra) "Extra artwork" else "$kind $volume",
    /** Large enough for the lifted cover, where that is less than the whole picture. */
    val largeUrl: String = url,
)

internal fun MangaDexArtwork.asCover() = TitleCover(id, url, thumbnailUrl, volume, locale, label = label)

internal fun BakaCover.asCover(): TitleCover {
    val kind = when {
        index.isNullOrBlank() -> CoverKind.Extra
        type == "volume" -> CoverKind.Volume
        type == "season" -> CoverKind.Season
        else -> CoverKind.Extra
    }
    return TitleCover("baka-$id", url, sized(TileWidth), index.takeIf { kind != CoverKind.Extra }, language, kind, number.takeIf { kind != CoverKind.Extra }, largeUrl = sized(LargeWidth))
}

@Composable
internal fun coverName(cover: TitleCover): String = when (cover.kind) {
    CoverKind.Volume -> stringResource(MR.strings.tsuzuki_volume_number, cover.volume.orEmpty())
    CoverKind.Season -> stringResource(MR.strings.tsuzuki_season_number, cover.volume.orEmpty())
    CoverKind.Extra -> stringResource(MR.strings.tsuzuki_cover_without_volume)
}

/** Enough for a tile on any screen, and for the lifted cover on most. */
internal const val TileWidth = 480
private const val LargeWidth = 960
