package dev.errnolink.tsuzuki.ui.shell

import android.os.SystemClock
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar
import dev.errnolink.tsuzuki.ui.motion.openTitle
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** What was pulled for is at work at least this long, so that the ring is no flash. */
private const val LeastMillis = 600L

/** Where the page's edge appears under a header with a title of one line. */
@Composable
internal fun headerFoot(): Dp = statusBarTopInset() + TsuzukiTopBar.bodyHeightDp.dp

/** The words for a source that is loaded. */
@Composable
internal fun sourceWords(name: String): PullWords = PullWords(
    loading = stringResource(MR.strings.tsuzuki_pull_loading, name),
    failed = stringResource(MR.strings.tsuzuki_source_failed, name),
)

/**
 * A page that a pull loads again. It moves and looks as the Library does, see [PullPage]; its gap is its own and one
 * line high, because nothing drops into it. A pull while something loads shows that and starts nothing.
 */
@Composable
internal fun ShellRefresh(
    load: PullLoad,
    words: PullWords,
    list: ScrollableState,
    onRefresh: () -> Unit,
    /** Null where nobody can stop what loads. */
    onCancel: (() -> Unit)? = null,
    enabled: Boolean = true,
    /** Of what is loaded: what was said about another one goes with it. */
    of: Any? = null,
    top: Dp = headerFoot(),
    behind: Boolean = false,
    content: @Composable () -> Unit,
) {
    val state = rememberSaveable(saver = PullPanelState.Saver) { PullPanelState() }
    remember(state) { state.begin(load, words, onCancel != null) }
    val latest by rememberUpdatedState(load)
    val refresh by rememberUpdatedState(onRefresh)
    val cancel by rememberUpdatedState(onCancel)
    var askedAt by remember { mutableLongStateOf(-LeastMillis) }
    var called by remember { mutableStateOf(of) }
    val ask = remember {
        {
            askedAt = SystemClock.uptimeMillis()
            refresh()
        }
    }
    SideEffect {
        state.call(words, onCancel != null, another = called != of)
        called = of
        state.onCancel = { cancel?.invoke() }
        state.onRetry = { _, _ -> ask() }
    }
    LaunchedEffect(state) {
        snapshotFlow { latest }.collectLatest {
            if (it !is PullLoad.Working && state.shown) delay(askedAt + LeastMillis - SystemClock.uptimeMillis())
            state.take(it)
        }
    }
    // Whoever comes back from a title finds the page as it always is.
    val navigator = LocalNavigator.current
    LaunchedEffect(navigator?.lastItem) { if (navigator?.lastItem is MangaScreen) state.leave() }
    PullMotion(state)
    HeaderPullAction(state, stringResource(MR.strings.tsuzuki_refresh))
    PullPage(top, enabled, list, { !list.canScrollBackward }, ask, onOpen = {}, state = state, behind = behind, content = content)
}

/** A page whose pull starts an update of the library, and shows the panel that Library and Feed show. */
@Composable
internal fun ShellUpdate(
    list: ScrollableState,
    onUpdate: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val navigator = LocalNavigator.currentOrThrow
    LocalPullPanel.current?.let { HeaderPullAction(it, stringResource(MR.strings.action_update_library)) }
    PullPage(headerFoot(), enabled, list, { !list.canScrollBackward }, onUpdate, onOpen = { openTitle(navigator, it) }, content = content)
}

/** What stands in for the pull on the name in the header, for those who can't pull. */
internal class PullAction(val state: PullPanelState, val label: String)

internal val LocalHeaderPullAction = compositionLocalOf<PullAction?> { null }

@Composable
private fun HeaderPullAction(state: PullPanelState, label: String) {
    val owner = LocalShellTopOwner.current ?: return
    if (!LocalShellTopActive.current) return
    SideEffect { ShellTopControls.declarations[owner]?.pulled = state }
    DisposableEffect(owner, state, label) {
        val action = PullAction(state, label)
        ShellTopControls.pulls[owner] = action
        onDispose { if (ShellTopControls.pulls[owner] === action) ShellTopControls.pulls.remove(owner) }
    }
}

/** For the name of the page in the header. */
@Composable
internal fun headerPullAction(): SemanticsPropertyReceiver.() -> Unit {
    val action = LocalHeaderPullAction.current ?: return {}
    return { customActions = listOf(CustomAccessibilityAction(action.label) { action.state.start(); true }) }
}
