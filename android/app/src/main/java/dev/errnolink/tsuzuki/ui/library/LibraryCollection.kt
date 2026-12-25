package dev.errnolink.tsuzuki.ui.library

import exh.source.MERGED_SOURCE_ID
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.source.local.LocalSource

internal fun matchesMergedFilter(filter: TriState, sourceId: Long): Boolean =
    applyFilter(filter) { sourceId == MERGED_SOURCE_ID }

internal fun matchesMergedFilter(filter: TriState, sourceId: Long, isMerged: Boolean): Boolean =
    applyFilter(filter) { sourceId == MERGED_SOURCE_ID || isMerged }

internal fun matchesSourcePrefixQuery(querySource: String, sourceIds: List<Long>): Boolean =
    if (querySource.equals("local", ignoreCase = true)) {
        LocalSource.ID in sourceIds
    } else {
        val parsed = querySource.toLongOrNull()
        parsed != null && parsed in sourceIds
    }

internal fun matchesSourceTextQuery(query: String, sourceNames: List<String>, sourceIds: List<Long>): Boolean =
    sourceNames.any { it.contains(query, ignoreCase = true) } ||
        sourceIds.any { it != LocalSource.ID && it.toString() == query }

internal fun matchesMissingChaptersFilter(filter: TriState, missingChapters: Long): Boolean =
    applyFilter(filter) { missingChapters > 0 }

internal fun matchesUnavailableChaptersFilter(filter: TriState, unavailableChapters: Long): Boolean =
    applyFilter(filter) { unavailableChapters > 0 }
