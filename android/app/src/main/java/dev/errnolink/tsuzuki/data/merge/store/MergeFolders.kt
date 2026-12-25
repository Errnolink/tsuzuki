package dev.errnolink.tsuzuki.data.merge.store

import eu.kanade.tachiyomi.data.download.DownloadProvider
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The download folders of a listing, named as the download provider names them. Nothing is moved or renamed. */
internal object MergeFolders {
    val tokens: FolderTokens = FolderTokens { source, title ->
        val provider = runCatching { Injekt.get<DownloadProvider>() }.getOrNull() ?: return@FolderTokens null to null
        val sources = runCatching { Injekt.get<SourceManager>() }.getOrNull() ?: return@FolderTokens null to null
        val sourceDir = sources.get(source)?.let { runCatching { provider.getSourceDirName(it) }.getOrNull() }
        val titleDir = runCatching { provider.getMangaDirName(title) }.getOrNull()
        sourceDir to titleDir
    }
}
