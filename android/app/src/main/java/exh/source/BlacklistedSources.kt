@file:Suppress("PropertyName")

package exh.source

import dev.errnolink.tsuzuki.extension.EhSite
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.online.HttpSource

object BlacklistedSources {
    // Compatible sources now coexist with the built-ins. Keep the old restriction for an
    // unverified package or one that doesn't actually provide a matching gallery source.
    internal fun isBlacklisted(extension: Extension, blacklistEnabled: Boolean, isHentaiEnabled: Boolean): Boolean {
        if (!blacklistEnabled || !isHentaiEnabled || extension.pkgName != EH_PACKAGE) return false
        return when (extension) {
            is Extension.Installed -> extension.sources.none {
                it is HttpSource && EhSite.forExtension(it.id, it.baseUrl) != null
            }
            is Extension.Available -> extension.sources.none { EhSite.forExtension(it.id, it.baseUrl) != null }
            is Extension.Untrusted -> true
        }
    }

    var HIDDEN_SOURCES = setOf(
        MERGED_SOURCE_ID,
    )
}
