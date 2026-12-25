package dev.errnolink.tsuzuki.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.library.service.LibraryPreferences

/** The language and source badges start switched off, until the reader switches them on. */
@Composable
internal fun Preference<Boolean>.orOff(): Boolean {
    val chosen: Boolean? by chosenValue()
    return chosen ?: false
}

/** The value the reader set, null while there is none. Setting the default is a choice too. */
@Composable
internal fun <T> Preference<T>.chosenValue(): State<T?> =
    remember(this) { changes().map { value -> value.takeIf { isSet() } } }
        .collectAsState(remember(this) { get().takeIf { isSet() } })

/** [this] with the language and source badges only where the reader switched them on. */
@Composable
internal fun LibraryTileBadges.asChosen(preferences: LibraryPreferences): LibraryTileBadges {
    val language = remember(preferences) { preferences.languageBadge() }.orOff()
    val source = remember(preferences) { preferences.sourceBadge() }.orOff()
    return if (language == this.language && source == this.source) this else copy(language = language, source = source)
}
