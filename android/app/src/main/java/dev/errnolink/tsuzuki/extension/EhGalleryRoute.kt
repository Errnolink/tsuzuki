package dev.errnolink.tsuzuki.extension

import android.net.Uri
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EH_PACKAGE
import exh.source.eHentaiSourceIds
import exh.source.getMainSource
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal fun SourceManager.gallerySources(
    uri: Uri,
    preferences: SourcePreferences,
    intercept: Boolean = false,
): List<UrlImportableSource> {
    val languages = preferences.enabledLanguages().get()
    val disabled = preferences.disabledSources().get()
    val site = EhSite.forHost(uri.host)
    if (site != null) {
        if (uri.scheme != "http" && uri.scheme != "https") return emptyList()
        val installed = Injekt.get<ExtensionManager>().installedExtensionsFlow.value
        return site.gallerySources(getVisibleSources(), installed, languages, disabled)
    }
    return getVisibleSources().mapNotNull { source ->
        val candidate = source.getMainSource<UrlImportableSource>() ?: return@mapNotNull null
        if (intercept && candidate !is MangaDex) return@mapNotNull null
        if (candidate.lang !in languages || candidate.id.toString() in disabled) return@mapNotNull null
        try {
            candidate.takeIf { it.matchesUri(uri) }
        } catch (_: Exception) {
            null
        }
    }
}

internal fun EhSite.gallerySources(
    sources: Collection<Source>,
    installed: List<Extension.Installed>,
    languages: Set<String>,
    disabled: Set<String>,
): List<UrlImportableSource> {
    val galleryPackages = installed.filter { it.pkgName == EH_PACKAGE || it.pkgName == EXH_PACKAGE }
    return sources.mapNotNull { source ->
        if (source !is HttpSource || source.lang !in languages || source.id.toString() in disabled) return@mapNotNull null
        if (source.id !in ids) {
            // A new key is only an alias if the trusted package actually supplied this instance.
            if (source.id in eHentaiSourceIds || galleryPackages.none { pkg -> pkg.sources.any { it === source } }) {
                return@mapNotNull null
            }
            if (EhSite.forExtension(source.id, source.baseUrl) != this) return@mapNotNull null
        }
        source as? UrlImportableSource ?: ExtensionGalleryRoute(source, hosts)
    }.sortedBy { it.lang != "all" }
}

// Extension APKs need not implement the app-specific UrlImportableSource. Only adapt the
// manifest's gallery route; actual detail, chapter and page calls still use the installed source.
private class ExtensionGalleryRoute(
    source: Source,
    override val matchingHosts: List<String>,
) : UrlImportableSource, Source by source {
    override suspend fun mapUrlToMangaUrl(uri: Uri): String? = canonicalGalleryUrl(uri.encodedPath)
}

private val galleryPath = Regex("/g/([0-9]+)/([a-zA-Z0-9]+)/?")

internal fun canonicalGalleryUrl(path: String?): String? {
    val match = galleryPath.matchEntire(path ?: return null) ?: return null
    return EHentaiSearchMetadata.idAndTokenToUrl(match.groupValues[1], match.groupValues[2])
}
