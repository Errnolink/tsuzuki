package dev.errnolink.tsuzuki.ui.more

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.settings.ConfirmSheet
import dev.errnolink.tsuzuki.ui.settings.SettingsScaffold
import dev.errnolink.tsuzuki.ui.settings.SettingsTextField
import eu.kanade.presentation.util.Screen
import exh.ui.batchadd.BatchAddScreenModel
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Tsuzuki-styled gallery batch add. The upstream Komikku screen bodies
 * (exh.ui.batchadd.BatchAddScreen) stay skipped; the upstream
 * BatchAddScreenModel drives this screen unchanged.
 */
object TsuzukiBatchAddScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiBatchAddScreen

    @ReadOnlyComposable
    @Composable
    fun getTitle(): String = stringResource(SYMR.strings.batch_add)

    @Composable
    override fun Content() {
        val screenModel = rememberScreenModel { BatchAddScreenModel() }
        val state by screenModel.state.collectAsState()
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current

        if (state.dialog is BatchAddScreenModel.Dialog.NoGalleriesSpecified) {
            ConfirmSheet(
                visible = true,
                title = stringResource(SYMR.strings.batch_add_no_valid_galleries),
                message = stringResource(SYMR.strings.batch_add_no_valid_galleries_message),
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = screenModel::dismissDialog,
                onDismissRequest = screenModel::dismissDialog,
            )
        }

        SettingsScaffold(
            title = stringResource(SYMR.strings.batch_add),
            navigateUp = navigator::pop,
        ) {
            when (state.state) {
                BatchAddScreenModel.State.INPUT -> {
                    item(key = "batch-add-input") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            androidx.compose.material3.Text(
                                text = stringResource(SYMR.strings.eh_batch_add_title),
                                style = TsuzukiTheme.typography.sectionHeader,
                            )
                            SettingsTextField(
                                value = state.galleries,
                                onValueChange = screenModel::updateGalleries,
                                modifier = Modifier.padding(vertical = 12.dp),
                                singleLine = false,
                            )
                            androidx.compose.material3.Text(
                                text = stringResource(SYMR.strings.md_batch_add_description) +
                                    if (screenModel.isHentaiEnabled) {
                                        stringResource(SYMR.strings.eh_batch_add_description)
                                    } else {
                                        ""
                                    },
                                style = TsuzukiTheme.typography.footnote,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                            InsetGroupedList {
                                GroupedRow(
                                    title = stringResource(SYMR.strings.eh_batch_add_button),
                                    onClick = { screenModel.addGalleries(context) },
                                )
                            }
                            androidx.compose.material3.Text(
                                text = stringResource(KMR.strings.batch_add_description),
                                style = TsuzukiTheme.typography.footnote,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                BatchAddScreenModel.State.PROGRESS -> {
                    item(key = "batch-add-progress") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            androidx.compose.material3.Text(
                                text = stringResource(SYMR.strings.eh_batch_add_adding_galleries),
                                style = TsuzukiTheme.typography.sectionHeader,
                            )
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = {
                                    if (state.progressTotal > 0) {
                                        state.progress.toFloat() / state.progressTotal
                                    } else {
                                        0f
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                            )
                            androidx.compose.material3.Text(
                                text = "${state.progress}/${state.progressTotal}",
                                style = TsuzukiTheme.typography.footnote,
                            )
                        }
                    }
                    itemsIndexedEvents(state.events)
                    if (state.progress == state.progressTotal) {
                        item(key = "batch-add-finish") {
                            InsetGroupedList(Modifier.padding(vertical = 8.dp)) {
                                GroupedRow(
                                    title = stringResource(SYMR.strings.eh_batch_add_finish),
                                    onClick = screenModel::finish,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedEvents(events: List<String>) {
    events.forEachIndexed { index, text ->
        item(key = "batch-add-${index + text.hashCode()}") {
            androidx.compose.material3.Text(
                text = text,
                style = TsuzukiTheme.typography.footnote,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}
