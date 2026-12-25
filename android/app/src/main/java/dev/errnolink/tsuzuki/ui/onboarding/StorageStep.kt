package dev.errnolink.tsuzuki.ui.onboarding

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.errnolink.tsuzuki.designsystem.Banner
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.NoticeTone
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsDownloadScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.storage.service.StorageManager.Companion.directoryAccessible
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.presentation.more.onboarding.OnboardingStep

internal class StorageStep : OnboardingStep {

    private val storagePref = Injekt.get<StoragePreferences>().baseStorageDirectory()

    private var _isComplete by mutableStateOf(false)

    override val isComplete: Boolean
        get() = _isComplete

    @Composable
    override fun Content() {
        val context = LocalContext.current

        val pickStorageLocation = TsuzukiSettingsDownloadScreen.storageLocationPicker(storagePref)

        val storageDir by storagePref.collectAsState()
        var locationValid by remember(storageDir) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(storageDir) {
            val valid = withContext(Dispatchers.IO) { directoryAccessible(context, storageDir) }
            locationValid = valid
            _isComplete = valid
        }

        InsetGroupedList(
            footer = stringResource(MR.strings.onboarding_storage_help_info, stringResource(MR.strings.app_name)),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(TsuzukiSpacing.row),
                verticalArrangement = Arrangement.spacedBy(TsuzukiSpacing.medium),
            ) {
                TsuzukiText(
                    stringResource(
                        MR.strings.onboarding_storage_info,
                        stringResource(MR.strings.app_name),
                        TsuzukiSettingsDownloadScreen.storageLocationText(storagePref),
                    ),
                    style = TsuzukiTheme.typography.callout,
                    color = TsuzukiTheme.colors.secondary,
                )

                PillButton(
                    label = stringResource(MR.strings.onboarding_storage_action_select),
                    onClick = {
                        try {
                            pickStorageLocation.launch(null)
                        } catch (e: ActivityNotFoundException) {
                            context.toast(MR.strings.file_picker_error)
                        }
                    },
                    prominent = false,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (storageDir != null) {
                    if (locationValid == true) {
                        Banner(
                            TsuzukiSettingsDownloadScreen.storageLocationText(storagePref),
                            tone = NoticeTone.Success,
                        )
                    } else if (locationValid == false) {
                        Banner(
                            stringResource(MR.strings.tsuzuki_storage_inaccessible),
                            tone = NoticeTone.Error,
                        )
                    }
                }
            }
        }
    }
}
