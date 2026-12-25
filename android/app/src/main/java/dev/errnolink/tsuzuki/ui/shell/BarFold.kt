package dev.errnolink.tsuzuki.ui.shell

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.chase
import dev.errnolink.tsuzuki.preference.BarHiding
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Page travel that sends the bar to its other side, on every tab and in both directions. */
internal val FoldDistance = 32.dp

/** The page has stopped for this long before a bar that only leaned stands up again. */
private const val FoldRestMillis = 140L

/** How the floating bar makes room while the page moves, and how far along it is. */
internal class BarFold(val hiding: BarHiding, val progress: () -> Float)

/**
 * The one progress behind both ways of making room. The page only says where the bar should be
 * ([dev.errnolink.tsuzuki.designsystem.FoldPull]); one spring takes it there and turns with it halfway,
 * so a flick and a slow drag look the same. With animations off the bar goes straight to its end.
 */
@Composable
internal fun rememberBarFold(glass: GlassContext, folded: Boolean): BarFold {
    val reduced = TsuzukiTheme.motion.reduced
    val preference = remember { Injekt.get<TsuzukiPreferences>().barHiding() }
    val chosen by preference.collectAsState()
    val accessibility = LocalContext.current.getSystemService<AccessibilityManager>()
    // A bar that is gone cannot be found by touch, so a screen reader always gets the folded one.
    val hiding = if (accessibility?.isTouchExplorationEnabled == true) BarHiding.FOLD else chosen
    val distance = with(LocalDensity.current) { FoldDistance.toPx() }
    // The same distance with animations off; the bar only does not lean on the way.
    SideEffect { glass.foldLeanPx = distance }

    val progress = remember { Animatable(if (folded) 1f else 0f) }
    val side by rememberUpdatedState(folded)
    LaunchedEffect(glass, reduced, distance) {
        progress.chase({ KasaneSprings.nav(reduced) }) {
            when {
                glass.searchActive -> 0f
                !reduced -> glass.foldPull.progress(distance)
                else -> if (side) 1f else 0f
            }
        }
    }
    LaunchedEffect(glass) {
        snapshotFlow { glass.foldPull }.collectLatest { pull ->
            if (pull.pulledPx > 0f) {
                delay(FoldRestMillis)
                glass.settleFold()
            }
        }
    }
    return remember(hiding) { BarFold(hiding, progress::value) }
}
