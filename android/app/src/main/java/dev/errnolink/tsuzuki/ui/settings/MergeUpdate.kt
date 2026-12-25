package dev.errnolink.tsuzuki.ui.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.errnolink.tsuzuki.data.merge.store.MergeConversionStart
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.designsystem.PullDownConfirmSheet
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import logcat.LogPriority
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Asks once after the app was updated, when old merged titles are here. Settings, Advanced offers it from then on. */
@Composable
fun MergeUpdateHost() {
    if (!MergeStoreSwitch.ENABLED) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val asked = remember { Injekt.get<TsuzukiPreferences>().mergeUpdateAsked() }
    var ask by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // A new reader has nothing to move and meets the welcome pages first.
        if (asked.get() || !Injekt.get<BasePreferences>().shownOnboardingFlow().get()) return@LaunchedEffect
        ask = withIOContext { MergeConversionStart(context.applicationContext).waiting() } > 0
    }
    MergeUpdateSheet(
        visible = ask,
        onConfirm = {
            ask = false
            // The sheet closes itself first. Only a run that ends takes the question away.
            asked.set(false)
            scope.updateMergedTitles(context.applicationContext)
        },
        onDismissRequest = {
            ask = false
            asked.set(true)
        },
    )
}

@Composable
internal fun MergeUpdateSheet(visible: Boolean, onConfirm: () -> Unit, onDismissRequest: () -> Unit) = PullDownConfirmSheet(
    visible = visible,
    title = stringResource(MR.strings.tsuzuki_merge_update),
    message = stringResource(MR.strings.tsuzuki_merge_update_question),
    confirmLabel = stringResource(MR.strings.ext_update),
    destructive = false,
    onConfirm = onConfirm,
    onDismissRequest = onDismissRequest,
)

/** Goes on when the page is left. A run that was cut off is asked for again at the next start. */
internal fun CoroutineScope.updateMergedTitles(context: Context) {
    launchNonCancellable {
        withUIContext { context.toast(MR.strings.tsuzuki_merge_update_running) }
        val result = try {
            MergeConversionStart(context).run()
        } catch (e: Exception) {
            // For example a full disk. The title it was at went back to how it was; asking again goes on from there.
            logcat(LogPriority.ERROR, e) { "The merged titles did not all move" }
            withUIContext { context.toast(MR.strings.tsuzuki_merge_failed) }
            return@launchNonCancellable
        }
        withUIContext {
            when (result) {
                is MergeConversionStart.Result.Done -> {
                    // What was refused stays as it is and is not asked for at every start.
                    if (result.left > 0) Injekt.get<TsuzukiPreferences>().mergeUpdateAsked().set(true)
                    context.toast(
                        if (result.left == 0) {
                            context.pluralStringResource(MR.plurals.tsuzuki_merge_update_done, result.moved, result.moved)
                        } else {
                            context.stringResource(MR.strings.tsuzuki_merge_update_some, result.moved, result.left)
                        },
                    )
                }
                MergeConversionStart.Result.Downloading -> context.toast(MR.strings.tsuzuki_merge_update_downloading)
                MergeConversionStart.Result.NoBackup -> context.toast(MR.strings.tsuzuki_merge_update_no_backup)
                MergeConversionStart.Result.Running -> Unit
            }
        }
    }
}
