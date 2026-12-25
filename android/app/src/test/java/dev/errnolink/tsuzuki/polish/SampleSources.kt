package dev.errnolink.tsuzuki.polish

import eu.kanade.domain.source.service.SourcePreferences
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal const val LongSource = "The Complete Archive of Translated Comics"
internal const val NoIconSource = "Velvet Scans"
internal const val ClearIconSource = "Mint Reader"

/** The names a list has to cope with come first: two of one name, a very long one, no icon and an icon on nothing. */
private val Named = listOf(
    "Harbor Comics" to "en", "Lantern Library" to "en", NoIconSource to "en", LongSource to "en", ClearIconSource to "en",
    "Twin Pages" to "en", "Twin Pages" to "fr", "Atelier Nord" to "fr", "Papel Verde" to "es", "Quiet Press" to "en",
)
private val Places = listOf("Amber", "Birch", "Cobalt", "Dune", "Ember", "Fjord", "Granite", "Hazel", "Indigo", "Juniper")
private val Kinds = listOf("Comics", "Scans", "Reader", "Manga", "Toons")

internal fun sampleSources(count: Int, art: SampleArt): List<SampleSource> =
    (Named + Kinds.flatMap { kind -> Places.map { "$it $kind" to "en" } }).take(count)
        .mapIndexed { index, (name, lang) -> SampleSource(name, lang, index % 5 * 4, art) }

/** [count] sources in all. The one on the phone counts from eleven on; below that it is hidden. */
internal fun RenderApplication.showSources(count: Int, pinned: Int = 0, untrusted: List<String> = emptyList()) {
    val local = count >= 11
    val shown = sampleSources(if (local) count - 1 else count, art)
    val preferences = Injekt.get<SourcePreferences>()
    preferences.disabledSources().set(if (local) emptySet() else setOf(LocalSource.ID.toString()))
    preferences.pinnedSources().set(shown.take(pinned).map { it.id.toString() }.toSet())
    preferences.lastUsedSource().delete()
    installSources(shown, setOf(NoIconSource), setOf(ClearIconSource), untrusted)
}
