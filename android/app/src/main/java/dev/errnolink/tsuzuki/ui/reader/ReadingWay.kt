package dev.errnolink.tsuzuki.ui.reader

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import tachiyomi.domain.manga.model.Manga
import eu.kanade.domain.manga.model.readingMode

/**
 * How a series is read and who decided it.
 *
 * @param own what the series was given for itself, or [ReadingMode.DEFAULT]
 * @param detected what its kind asks for, which wins over the shared choice when the reader may detect it
 * @param shared the choice for every series without its own
 */
internal data class ReadingWay(val own: ReadingMode, val detected: ReadingMode?, val shared: ReadingMode) {
    val mode: ReadingMode get() = if (own != ReadingMode.DEFAULT) own else detected ?: shared.orPages()
    val strip: Boolean get() = mode.type == ReadingMode.ViewerType.Webtoon
    val gaps: Boolean get() = mode == ReadingMode.CONTINUOUS_VERTICAL

    /**
     * Whether a new choice is kept for this series alone: always, unless the reader asked for all
     * series. A strip that was detected would win over the shared choice again, so even then
     * leaving it can only be said for the series itself.
     */
    fun keepsHere(onlyHere: Boolean): Boolean = onlyHere || detected != null

    /** What [strip] means for this series: the shared choice where it fits, else the usual one of its kind. */
    fun turnedTo(strip: Boolean): ReadingMode = when {
        strip == this.strip -> mode
        (shared.type == ReadingMode.ViewerType.Webtoon) == strip && shared.type != null -> shared
        strip -> ReadingMode.WEBTOON
        else -> ReadingMode.RIGHT_TO_LEFT
    }
}

private fun ReadingMode.orPages(): ReadingMode = if (this == ReadingMode.DEFAULT) ReadingMode.RIGHT_TO_LEFT else this

/** Emits when the shared reading mode changed and [manga] follows it. */
fun sharedReadingModeChanges(preferences: ReaderPreferences, manga: () -> Manga?): Flow<Int> =
    preferences.defaultReadingMode().changes()
        .distinctUntilChanged()
        .drop(1)
        .filter { ReadingMode.fromPreference(manga()?.readingMode?.toInt()) == ReadingMode.DEFAULT }
