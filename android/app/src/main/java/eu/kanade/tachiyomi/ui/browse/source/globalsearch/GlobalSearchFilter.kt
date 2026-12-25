package eu.kanade.tachiyomi.ui.browse.source.globalsearch

/** No pinned sources means the useful default is all enabled sources; otherwise keep the saved choice. */
internal fun effectiveGlobalSearchFilter(hasPinnedSources: Boolean, saved: SourceFilter): SourceFilter =
    if (!hasPinnedSources) SourceFilter.All else saved
