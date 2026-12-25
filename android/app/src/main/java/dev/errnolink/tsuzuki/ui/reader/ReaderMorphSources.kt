package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import dev.errnolink.tsuzuki.ui.reader.stage.StageCards

/** What the reader and the cards over it share. */
@Stable
internal class ReaderMorphSources {
    /** The room the reading sheet takes, so the page above it can have the rest. */
    val sheet = SheetRoom()

    /** Where the cards of the reader open. */
    val cards = StageCards()
}

internal val LocalReaderMorphSources = compositionLocalOf<ReaderMorphSources?> { null }

@Composable
internal fun rememberReaderMorphSources(): ReaderMorphSources = remember { ReaderMorphSources() }
