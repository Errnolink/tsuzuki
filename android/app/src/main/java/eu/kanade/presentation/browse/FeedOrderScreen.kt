package eu.kanade.presentation.browse

import tachiyomi.domain.source.model.FeedSavedSearch

internal val FeedSavedSearch.key inline get() = "feed-$id"
