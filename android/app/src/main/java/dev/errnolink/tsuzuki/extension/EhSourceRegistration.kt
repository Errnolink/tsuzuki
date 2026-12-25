package dev.errnolink.tsuzuki.extension

import android.content.Context
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.source.EHENTAI_EXT_SOURCES
import exh.source.EH_PACKAGE
import exh.source.EH_SOURCE_ID
import exh.source.EXHENTAI_EXT_SOURCES
import exh.source.EXH_SOURCE_ID
import exh.source.eHentaiSourceIds
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.domain.source.service.SourceManager

internal const val EXH_PACKAGE = "eu.kanade.tachiyomi.extension.all.exhentai"

internal enum class EhSite(val ids: Map<Long, String>, val hosts: List<String>) {
    EH(EHENTAI_EXT_SOURCES, listOf("e-hentai.org", "www.e-hentai.org", "g.e-hentai.org")),
    EX(EXHENTAI_EXT_SOURCES, listOf("exhentai.org", "www.exhentai.org"));

    companion object {
        fun forHost(host: String?): EhSite? {
            val normalized = host?.lowercase() ?: return null
            return entries.firstOrNull { normalized in it.hosts }
        }

        fun forExtension(id: Long, baseUrl: String): EhSite? {
            val site = forHost(baseUrl.toHttpUrlOrNull()?.host) ?: return null
            return site.takeIf { id !in eHentaiSourceIds || id in it.ids }
        }
    }
}

/** Only ExtensionLoader's successful (trusted) packages enter this projection. */
internal class SourceRegistration(
    installed: Collection<Extension.Installed>,
    private val isHentaiEnabled: Boolean,
    enableExhentai: Boolean,
    showNsfwSources: Boolean,
) {
    private val allowEx = isHentaiEnabled && enableExhentai && showNsfwSources
    private val alternateIds = mutableMapOf<Long, Long>()

    // Keep the package for extension management, but never offer a gated source in its settings.
    val extensions = installed.map { extension ->
        val galleryPackage = extension.pkgName == EH_PACKAGE || extension.pkgName == EXH_PACKAGE
        if (!galleryPackage && extension.sources.none { it.id in eHentaiSourceIds }) return@map extension
        val allowed = extension.sources.filter { source ->
            if (!galleryPackage && source.id !in eHentaiSourceIds) return@filter true
            if (!isHentaiEnabled || !showNsfwSources || source !is HttpSource) return@filter false
            val site = EhSite.forExtension(source.id, source.baseUrl) ?: return@filter false
            if (site == EhSite.EX && !allowEx) return@filter false
            if (source.id !in site.ids) {
                val lang = if (source.lang == "pt") "pt-BR" else source.lang
                site.ids.entries.firstOrNull { it.value == lang }?.let { alternateIds[source.id] = it.key }
            }
            true
        }
        if (allowed.size == extension.sources.size) extension else extension.copy(sources = allowed)
    }

    fun register(
        sources: MutableMap<Long, Source>,
        internalize: (Source) -> Source,
        builtIn: (id: Long, exh: Boolean, lang: String) -> Source,
    ): RegisteredSources {
        for (extension in extensions) {
            for (source in extension.sources) {
                sources[source.id] = internalize(source)
            }
        }
        // A newer extension may have changed a key for the same site/language. Do not rewrite
        // stored IDs or publish two browse rows. A lookup by the old ID must keep its own ID.
        val libraryOnly = mutableMapOf<Long, Lazy<Source>>()
        val replaced = mutableSetOf<Long>()
        for ((alternate, original) in alternateIds) {
            if (original in sources || !replaced.add(original)) {
                libraryOnly[alternate] = lazyOf(sources.remove(alternate)!!)
            }
        }
        if (isHentaiEnabled) {
            for (site in EhSite.entries) {
                if (site == EhSite.EX && !allowEx) continue
                for ((id, lang) in site.ids) {
                    if (id in sources) continue
                    if (id in replaced) {
                        libraryOnly[id] = lazy { builtIn(id, site == EhSite.EX, lang) }
                    } else {
                        sources[id] = builtIn(id, site == EhSite.EX, lang)
                    }
                }
            }
        }
        return RegisteredSources(sources, libraryOnly)
    }
}

internal class RegisteredSources(
    private val active: Map<Long, Source> = emptyMap(),
    private val libraryOnly: Map<Long, Lazy<Source>> = emptyMap(),
) {
    val values get() = active.values
    operator fun get(id: Long) = active[id] ?: libraryOnly[id]?.value
    operator fun contains(id: Long) = id in active || id in libraryOnly
}

// Profiles, favorites and historical metadata need app-only APIs. Never cast an installed
// source to EHentai or give it the app's account client. A closed gate has no registered ID.
internal fun SourceManager.builtInEhSource(context: Context, exh: Boolean): EHentai? {
    val id = if (exh) EXH_SOURCE_ID else EH_SOURCE_ID
    val active = get(id) ?: return null
    return active as? EHentai ?: EHentai(id, exh, context)
}
