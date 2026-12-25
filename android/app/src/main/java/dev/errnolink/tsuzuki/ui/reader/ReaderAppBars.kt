package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageBars
import dev.errnolink.tsuzuki.ui.reader.stage.StageCards
import dev.errnolink.tsuzuki.ui.reader.stage.StagePageCounter
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import kotlinx.coroutines.flow.StateFlow

/**
 * All that lies around and over the pages of the reader. [state] says what is there, [actions] what it can ask for.
 * What follows every page turn reads [readerState] by itself: [state] stands still while the controls are away.
 */
@Composable
fun ReaderAppBars(
    state: ReaderBarsState,
    actions: ReaderBarsActions,
    readerState: StateFlow<ReaderViewModel.State>,
    glass: GlassContext,
) {
    var suppressStatusLine by remember { mutableStateOf(false) }
    // There is none before the first chapter has its viewer, and then there is nothing to show yet.
    val stage = state.layout.stage
    Box(Modifier.fillMaxSize()) {
        // edge glow rides over the page, under the chrome
        ReaderTurnGlow()
        if (stage != null) {
            ReaderStageBars(
                stage = stage,
                cards = LocalReaderMorphSources.current?.cards ?: remember { StageCards() },
                glass = glass,
                state = state,
                actions = actions,
                onSuppressStatusLineChange = { suppressStatusLine = it },
            )
        }
        ExhUtils(state.tools, actions.tools)
        ReaderProgressLine(
            readerState = readerState,
            stripProgress = state.pages.stripProgress.takeIf { state.pages.strip },
            rtl = state.pages.rtl,
            stage = stage,
        )
        if (stage != null) {
            StagePageCounter(
                stage,
                readerState,
                hidden = state.visible || suppressStatusLine,
                Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}
