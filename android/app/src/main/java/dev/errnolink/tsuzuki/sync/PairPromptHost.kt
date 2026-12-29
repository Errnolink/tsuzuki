package dev.errnolink.tsuzuki.sync

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.util.system.toast
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun PairPromptHost() {
    val context = LocalContext.current
    val request by PairDeepLink.pending.collectAsState()
    val current = request ?: return
    val syncPreferences = remember { Injekt.get<SyncPreferences>() }
    val existingHost = remember(current) {
        if (syncPreferences.isSyncEnabled()) syncPreferences.clientHost().get().takeIf { it.isNotBlank() } else null
    }
    val existingName = remember(current) {
        syncPreferences.pairedPcName.get().takeIf { it.isNotBlank() }
    }
    val details = remember(current, existingHost, existingName) {
        buildPairPromptDetails(current, existingHost, existingName)
    }

    DetentSheet(
        visible = true,
        title = details.title,
        onDismissRequest = { PairDeepLink.dismiss() },
        kind = SheetKind.Picker,
    ) {
        TsuzukiText(
            details.body,
            Modifier.padding(horizontal = 16.dp),
            TsuzukiTheme.typography.body,
            TsuzukiTheme.colors.text,
        )
        TsuzukiText(
            details.address,
            Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
            TsuzukiTheme.typography.footnote,
            TsuzukiTheme.colors.secondary,
        )
        details.replaceWarning?.let { warning ->
            TsuzukiText(
                warning,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                TsuzukiTheme.typography.footnote,
                TsuzukiTheme.colors.warning,
            )
        }
        details.publicWarning?.let { warning ->
            TsuzukiText(
                warning,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                TsuzukiTheme.typography.footnote,
                TsuzukiTheme.colors.destructive,
            )
        }
        PillButton(
            label = "Pair",
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 16.dp),
            large = true,
            onClick = {
                PairWithHub.pair(context, current)
                context.toast("Paired with ${current.name?.takeIf { it.isNotBlank() } ?: current.host}")
                PairDeepLink.dismiss()
            },
        )
    }
}
