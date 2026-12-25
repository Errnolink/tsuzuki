package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior

internal val DetailsStartPaneWidth = 360.dp
internal val DetailsEndPaneMaxWidth = 840.dp
internal val DetailsPaneGap = 24.dp

/** The cover beside its words needs a phone's width; more goes to the cover, up to where the chapters would lose. */
internal fun besidePaneWidth(page: Dp): Dp = (page * 0.385f).coerceIn(DetailsStartPaneWidth, 500.dp)

@Composable
internal fun DetailsTwoPane(
    headerState: LazyListState,
    bodyState: LazyListState,
    /** Null when the page around both panes is the glass's source. */
    glass: GlassContext?,
    contentPadding: PaddingValues,
    startWidth: Dp = DetailsStartPaneWidth,
    header: LazyListScope.() -> Unit,
    body: LazyListScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = if (glass == null) Modifier else Modifier.glassSource(glass)
    Row(modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = tsuzukiFlingBehavior(),
            state = headerState,
            modifier = Modifier.width(startWidth).then(source),
            contentPadding = contentPadding,
            content = header,
        )
        Spacer(Modifier.width(DetailsPaneGap))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            LazyColumn(
                flingBehavior = tsuzukiFlingBehavior(),
                state = bodyState,
                modifier = Modifier.fillMaxSize().widthIn(max = DetailsEndPaneMaxWidth).then(source),
                contentPadding = contentPadding,
                content = body,
            )
        }
    }
}
