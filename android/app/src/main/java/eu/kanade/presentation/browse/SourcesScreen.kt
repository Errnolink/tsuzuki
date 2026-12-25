package eu.kanade.presentation.browse

import tachiyomi.domain.source.model.Source

sealed interface SourceUiModel {
    data class Item(val source: Source) : SourceUiModel
    data class Header(val language: String, val isCategory: Boolean) : SourceUiModel
}
