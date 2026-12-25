package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import mihon.domain.extension.model.isValidExtensionSigningKey
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.Duration.Companion.seconds

@Composable
fun ExtensionStoreCreateDialog(
    onDismissRequest: () -> Unit,
    onCreate: (String) -> Unit,
    storeIndexUrls: Set<String>,
    processing: Boolean,
    errorMessage: String?,
) {
    val state = rememberTextFieldState()
    val storeAlreadyExists by remember(storeIndexUrls) {
        derivedStateOf {
            val indexUrl = state.text.toString()
            storeIndexUrls.contains(indexUrl)
        }
    }

    val focusRequester = remember { FocusRequester() }
    val canSubmit = !processing && state.text.isNotEmpty() && !storeAlreadyExists

    SettingsAlert(onDismissRequest = onDismissRequest,
    title = {
        TsuzukiText(text = stringResource(MR.strings.extensionStoresScreen_addStore_title))
    },
    text = {
        SettingsTextField(modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester),
        state = state,
        label = {
            TsuzukiText(text = stringResource(MR.strings.extensionStoresScreen_addStoreInput_inputLabel))
        },
        supportingText = {
            val msgRes = if (storeAlreadyExists) {
                MR.strings.extensionStoresScreen_addStore_alreadyExists
            } else {
                MR.strings.information_required_plain
            }
            TsuzukiText(text = errorMessage ?: stringResource(msgRes))
        },
        isError = errorMessage != null || storeAlreadyExists,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        lineLimits = TextFieldLineLimits.SingleLine,
        onKeyboardAction = { if (canSubmit) onCreate(state.text.toString()) },)
    },
    confirmButton = {
        PillButton(
            label = stringResource(
                resource = if (processing) {
                    MR.strings.extensionStoresScreen_addStore_processing
                } else {
                    MR.strings.action_add
                },
            ),
            onClick = { onCreate(state.text.toString()) },
            enabled = !processing && state.text.isNotEmpty() && !storeAlreadyExists,
        )
    },
    dismissButton = {
        PillButton(
            label = stringResource(MR.strings.action_cancel),
            onClick = onDismissRequest,
            prominent = false,
        )
    },)

    LaunchedEffect(focusRequester) {
        // TODO: https://issuetracker.google.com/issues/204502668
        delay(0.1.seconds)
        focusRequester.requestFocus()
    }
}

@Composable
fun ExtensionStoreDeleteDialog(
    onDismissRequest: () -> Unit,
    onDelete: () -> Unit,
    storeName: String,
    storeIndexUrl: String,
) {
    ConfirmSheet(
        visible = true,
        title = stringResource(MR.strings.extensionStoresScreen_deleteStore_title),
        message = stringResource(MR.strings.extensionStoresScreen_deleteStore_body, storeName, storeIndexUrl),
        confirmLabel = stringResource(MR.strings.action_delete),
        destructive = true,
        onConfirm = onDelete,
        onDismissRequest = onDismissRequest,
    )
}

@Composable
fun ExtensionStoreApproveDialog(
    onDismissRequest: () -> Unit,
    onApprove: () -> Unit,
    storeName: String,
    storeIndexUrl: String,
    signingKey: String,
    notice: String?,
) {
    val hasKey = isValidExtensionSigningKey(signingKey)
    ConfirmSheet(
        visible = true,
        title = if (hasKey) "Approve repository" else "No signing key yet",
        message = if (hasKey) {
            listOfNotNull(
                notice,
                "Trust $storeName ($storeIndexUrl) and pin its signing key?",
                "Signing key:\n$signingKey",
            ).joinToString("\n\n")
        } else {
            notice ?: "$storeName ($storeIndexUrl) can be approved once its signing key is known."
        },
        confirmLabel = if (hasKey) "Approve" else "Get signing key",
        destructive = false,
        onConfirm = onApprove,
        onDismissRequest = onDismissRequest,
    )
}

@Composable
fun ExtensionStoreConfirmDialog(
    onDismissRequest: () -> Unit,
    onCreate: () -> Unit,
    storeIndexUrl: String,
    storeAlreadyExists: Boolean,
    processing: Boolean,
    errorMessage: String?,
) {
    val state = rememberTextFieldState(initialText = storeIndexUrl)
    SettingsAlert(onDismissRequest = onDismissRequest,
    title = {
        TsuzukiText(text = stringResource(MR.strings.extensionStoresScreen_addStore_title))
    },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TsuzukiText(text = stringResource(MR.strings.extensionStoresScreen_addStoreDeeplink_bodyText))
            SettingsTextField(modifier = Modifier.fillMaxWidth(),
            state = state,
            readOnly = true,
            supportingText = when {
                storeAlreadyExists -> {
                    {
                        TsuzukiText(text = stringResource(MR.strings.extensionStoresScreen_addStore_alreadyExists))
                    }
                }
                errorMessage != null -> {
                    {
                        TsuzukiText(text = errorMessage)
                    }
                }
                else -> null
            },
            isError = errorMessage != null || storeAlreadyExists,)
        }
    },
    confirmButton = {
        PillButton(
            label = stringResource(
                resource = if (processing) {
                    MR.strings.extensionStoresScreen_addStore_processing
                } else {
                    MR.strings.action_add
                },
            ),
            onClick = onCreate,
            enabled = !storeAlreadyExists && !processing,
        )
    },
    dismissButton = {
        PillButton(
            label = stringResource(MR.strings.action_cancel),
            onClick = onDismissRequest,
            prominent = false,
        )
    },)
}
