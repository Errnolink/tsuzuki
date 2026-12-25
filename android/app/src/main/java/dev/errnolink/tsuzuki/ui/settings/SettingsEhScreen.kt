package dev.errnolink.tsuzuki.ui.settings

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.ehentai.EhImageLimits
import dev.errnolink.tsuzuki.extension.builtInEhSource
import dev.errnolink.tsuzuki.ui.library.rememberFavoritesSync
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.toast
import exh.eh.EHentaiUpdateWorker
import exh.eh.EHentaiUpdateWorkerConstants
import exh.eh.EHentaiUpdaterStats
import exh.favorites.FavoritesSyncStatus
import exh.log.xLogE
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EH_PACKAGE
import exh.source.ExhPreferences
import exh.ui.login.EhLoginActivity
import exh.uconfig.EHConfigurator
import exh.util.nullIfBlank
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.domain.manga.interactor.DeleteFavoriteEntries
import tachiyomi.domain.manga.interactor.GetExhFavoriteMangaWithMetadata
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Tsuzuki E-Hentai/ExHentai settings screen. Restores the Komikku EH preference surface
 * (login, gallery prefs, favorites sync, gallery update checker) on the Tsuzuki design
 * system; the upstream Komikku screen stays unrouted.
 */
object TsuzukiSettingsEhScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiSettingsEhScreen

    @Composable
    override fun Content() = TsuzukiPreferenceContent()

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = SYMR.strings.pref_category_eh

    override fun isEnabled(): Boolean = Injekt.get<ExhPreferences>().isHentaiEnabled().get()

    /**
     * Upstream parity: changing any gallery pref that is mirrored into the remote
     * e-hentai/exhentai settings profile queues the settings-upload dialog.
     */
    @Composable
    fun Reconfigure(
        exhPreferences: ExhPreferences,
        openWarnConfigureDialogController: () -> Unit,
    ) {
        var initialLoadGuard by remember { mutableStateOf(false) }
        val useHentaiAtHome by exhPreferences.useHentaiAtHome().collectAsState()
        val useJapaneseTitle by exhPreferences.useJapaneseTitle().collectAsState()
        val useOriginalImages by exhPreferences.exhUseOriginalImages().collectAsState()
        val ehTagFilterValue by exhPreferences.ehTagFilterValue().collectAsState()
        val ehTagWatchingValue by exhPreferences.ehTagWatchingValue().collectAsState()
        val settingsLanguages by exhPreferences.exhSettingsLanguages().collectAsState()
        val enabledCategories by exhPreferences.exhEnabledCategories().collectAsState()
        val imageQuality by exhPreferences.imageQuality().collectAsState()
        androidx.compose.runtime.DisposableEffect(
            useHentaiAtHome,
            useJapaneseTitle,
            useOriginalImages,
            ehTagFilterValue,
            ehTagWatchingValue,
            settingsLanguages,
            enabledCategories,
            imageQuality,
        ) {
            if (initialLoadGuard) {
                openWarnConfigureDialogController()
            }
            initialLoadGuard = true
            onDispose {}
        }
    }

    @Composable
    override fun getPreferences(): List<Preference> {
        val exhPreferences: ExhPreferences = remember { Injekt.get() }
        val getFlatMetadataById: GetFlatMetadataById = remember { Injekt.get() }
        val deleteFavoriteEntries: DeleteFavoriteEntries = remember { Injekt.get() }
        val getExhFavoriteMangaWithMetadata: GetExhFavoriteMangaWithMetadata = remember { Injekt.get() }
        val exhentaiEnabled by exhPreferences.enableExhentai().collectAsState()
        var runConfigureDialog by remember { mutableStateOf(false) }
        val openWarnConfigureDialogController = { runConfigureDialog = true }

        Reconfigure(exhPreferences, openWarnConfigureDialogController)

        ExhConfigureDialog(run = runConfigureDialog, onRunning = { runConfigureDialog = false })

        return listOf(
            newGroup(
                title = stringResource(MR.strings.source_settings),
                items = listOf(
                    incognitoMode(exhPreferences),
                    enhancedBrowse(exhPreferences),
                ),
            ),
            newGroup(
                title = stringResource(SYMR.strings.ehentai_prefs_account_settings),
                items = listOf(
                    enableExhentaiPreference(exhPreferences, openWarnConfigureDialogController),
                    useHentaiAtHome(exhentaiEnabled, exhPreferences),
                    useJapaneseTitle(exhentaiEnabled, exhPreferences),
                    useOriginalImages(exhentaiEnabled, exhPreferences),
                    loadOriginals(exhentaiEnabled, exhPreferences),
                    imageLimits(exhentaiEnabled),
                    requestInterval(exhPreferences),
                    watchedTags(exhentaiEnabled),
                    tagFilterThreshold(exhentaiEnabled, exhPreferences),
                    tagWatchingThreshold(exhentaiEnabled, exhPreferences),
                    settingsLanguages(exhentaiEnabled, exhPreferences),
                    enabledCategories(exhentaiEnabled, exhPreferences),
                    watchedListDefaultState(exhentaiEnabled, exhPreferences),
                    searchWatchedTags(exhentaiEnabled, exhPreferences),
                    imageQualityPreference(exhentaiEnabled, exhPreferences),
                ),
            ),
            newGroup(
                title = stringResource(SYMR.strings.favorites_sync),
                items = listOf(
                    syncNow(),
                    readOnlySync(exhPreferences),
                    syncFavoriteNotes(),
                    lenientSync(exhPreferences),
                    forceSyncReset(deleteFavoriteEntries),
                ),
            ),
            newGroup(
                title = stringResource(SYMR.strings.gallery_update_checker),
                items = listOf(
                    updateCheckerFrequency(exhPreferences),
                    autoUpdateRequirements(exhPreferences),
                    updaterStatistics(
                        exhPreferences,
                        getExhFavoriteMangaWithMetadata,
                        getFlatMetadataById,
                    ),
                ),
            ),
        )
    }

    @Composable
    private fun incognitoMode(
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.ehIncognitoMode(),
            title = stringResource(MR.strings.pref_incognito_mode),
            subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
            onValueChanged = { newVal ->
                 Injekt.get<ToggleIncognito>().await(EH_PACKAGE, newVal)
                 true
            },
        )
    }

    @Composable
    private fun enableExhentaiPreference(
        exhPreferences: ExhPreferences,
        openWarnConfigureDialogController: () -> Unit,
    ): Preference.PreferenceItem.SwitchPreference {
        val context = LocalContext.current
        val value by exhPreferences.enableExhentai().collectAsState()
        val activityResultContract =
            rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                if (it.resultCode == Activity.RESULT_OK) {
                    // Upload settings
                    openWarnConfigureDialogController()
                }
            }
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.enableExhentai(),
            title = stringResource(SYMR.strings.enable_exhentai),
            subtitle = if (!value) {
                stringResource(SYMR.strings.requires_login)
            } else {
                null
            },
            onValueChanged = { newVal ->
                if (!newVal) {
                    exhPreferences.enableExhentai().set(false)
                    true
                } else {
                    activityResultContract.launch(EhLoginActivity.newIntent(context))
                    false
                }
            },
        )
    }

    @Composable
    private fun useHentaiAtHome(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.ListPreference<Int> {
        return Preference.PreferenceItem.ListPreference(
            preference = exhPreferences.useHentaiAtHome(),
            entries = persistentMapOf(
                0 to stringResource(SYMR.strings.use_hentai_at_home_option_1),
                1 to stringResource(SYMR.strings.use_hentai_at_home_option_2),
            ),
            title = stringResource(SYMR.strings.use_hentai_at_home),
            subtitle = stringResource(SYMR.strings.use_hentai_at_home_summary),
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun useJapaneseTitle(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        val value by exhPreferences.useJapaneseTitle().collectAsState()
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.useJapaneseTitle(),
            title = stringResource(SYMR.strings.show_japanese_titles),
            subtitle = if (value) {
                stringResource(SYMR.strings.show_japanese_titles_option_1)
            } else {
                stringResource(SYMR.strings.show_japanese_titles_option_2)
            },
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun useOriginalImages(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        val value by exhPreferences.exhUseOriginalImages().collectAsState()
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.exhUseOriginalImages(),
            title = stringResource(SYMR.strings.use_original_images),
            subtitle = if (value) {
                stringResource(SYMR.strings.use_original_images_on)
            } else {
                stringResource(SYMR.strings.use_original_images_off)
            },
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun loadOriginals(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.ehLoadOriginals(),
            title = stringResource(MR.strings.tsuzuki_eh_load_originals),
            subtitle = stringResource(MR.strings.tsuzuki_eh_load_originals_summary),
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun imageLimits(exhentaiEnabled: Boolean): Preference.PreferenceItem.TextPreference {
        var sheetOpen by remember { mutableStateOf(false) }
        if (sheetOpen) {
            val context = LocalContext.current
            val text by produceState<String?>(null) { value = withIOContext { imageLimitsText(context) } }
            ConfirmSheet(
                visible = true,
                title = stringResource(MR.strings.tsuzuki_eh_image_limits),
                message = text ?: stringResource(MR.strings.loading),
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = { sheetOpen = false },
                onDismissRequest = { sheetOpen = false },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.tsuzuki_eh_image_limits),
            enabled = exhentaiEnabled,
            onClick = { sheetOpen = true },
        )
    }

    private suspend fun imageLimitsText(context: Context): String = try {
        // The overview lives on E-Hentai, also for ExHentai
        val source = Injekt.get<SourceManager>().builtInEhSource(context, exh = false)
        when (val limits = source?.getImageLimits()) {
            null -> context.stringResource(SYMR.strings.please_login)
            is EhImageLimits.Words -> limits.text
            is EhImageLimits.Count -> listOfNotNull(
                context.stringResource(MR.strings.tsuzuki_eh_image_limits_used, limits.used, limits.limit),
                limits.perMinute?.let { context.pluralStringResource(MR.plurals.tsuzuki_eh_image_limits_rate, it, it) },
                limits.resetCost?.let { context.stringResource(MR.strings.tsuzuki_eh_image_limits_reset, it) },
            ).joinToString("\n")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e)
        e.message ?: context.stringResource(MR.strings.unknown_error)
    }

    @Composable
    private fun requestInterval(exhPreferences: ExhPreferences): Preference.PreferenceItem.ListPreference<Int> {
        return Preference.PreferenceItem.ListPreference(
            preference = exhPreferences.ehRequestInterval(),
            entries = persistentMapOf(
                0 to stringResource(MR.strings.tsuzuki_eh_interval_none),
                500 to stringResource(MR.strings.tsuzuki_eh_interval_half),
                1000 to pluralStringResource(MR.plurals.tsuzuki_eh_interval_seconds, 1, 1),
                2000 to pluralStringResource(MR.plurals.tsuzuki_eh_interval_seconds, 2, 2),
                3000 to pluralStringResource(MR.plurals.tsuzuki_eh_interval_seconds, 3, 3),
            ),
            title = stringResource(MR.strings.tsuzuki_eh_interval),
        )
    }

    @Composable
    private fun watchedTags(exhentaiEnabled: Boolean): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.watched_tags),
            subtitle = stringResource(SYMR.strings.watched_tags_summary),
            enabled = exhentaiEnabled,
            onClick = {
                context.startActivity(
                    WebViewActivity.newIntent(
                        context,
                        url = "https://exhentai.org/mytags",
                        title = context.stringResource(SYMR.strings.watched_tags_exh),
                    ),
                )
            },
        )
    }

    @Composable
    private fun tagFilterThreshold(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.TextPreference {
        val value by exhPreferences.ehTagFilterValue().collectAsState()
        var sheetOpen by remember { mutableStateOf(false) }
        if (sheetOpen) {
            EhThresholdSheet(
                visible = true,
                title = stringResource(SYMR.strings.tag_filtering_threshold),
                initialValue = value,
                valueRange = -9999..0,
                outsideRangeError = stringResource(SYMR.strings.tag_filtering_threshhold_error),
                summary = stringResource(SYMR.strings.tag_filtering_threshhold_summary, value),
                onDismissRequest = { sheetOpen = false },
            ) {
                sheetOpen = false
                exhPreferences.ehTagFilterValue().set(it)
            }
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.tag_filtering_threshold),
            subtitle = stringResource(SYMR.strings.tag_filtering_threshhold_summary, value),
            enabled = exhentaiEnabled,
            onClick = { sheetOpen = true },
        )
    }

    @Composable
    private fun tagWatchingThreshold(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.TextPreference {
        val value by exhPreferences.ehTagWatchingValue().collectAsState()
        var sheetOpen by remember { mutableStateOf(false) }
        if (sheetOpen) {
            EhThresholdSheet(
                visible = true,
                title = stringResource(SYMR.strings.tag_watching_threshhold),
                initialValue = value,
                valueRange = 0..9999,
                outsideRangeError = stringResource(SYMR.strings.tag_watching_threshhold_error),
                summary = stringResource(SYMR.strings.tag_watching_threshhold_summary, value),
                onDismissRequest = { sheetOpen = false },
            ) {
                sheetOpen = false
                exhPreferences.ehTagWatchingValue().set(it)
            }
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.tag_watching_threshhold),
            subtitle = stringResource(SYMR.strings.tag_watching_threshhold_summary, value),
            enabled = exhentaiEnabled,
            onClick = { sheetOpen = true },
        )
    }

    @Composable
    private fun settingsLanguages(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.TextPreference {
        val value by exhPreferences.exhSettingsLanguages().collectAsState()
        var sheetOpen by remember { mutableStateOf(false) }
        if (sheetOpen) {
            EhLanguagesSheet(
                visible = true,
                title = stringResource(SYMR.strings.language_filtering),
                initialValue = value,
                onDismissRequest = { sheetOpen = false },
                onValueChange = {
                    sheetOpen = false
                    exhPreferences.exhSettingsLanguages().set(it)
                },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.language_filtering),
            subtitle = stringResource(SYMR.strings.language_filtering_summary),
            enabled = exhentaiEnabled,
            onClick = { sheetOpen = true },
        )
    }

    @Composable
    private fun enabledCategories(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.TextPreference {
        val value by exhPreferences.exhEnabledCategories().collectAsState()
        var sheetOpen by remember { mutableStateOf(false) }
        if (sheetOpen) {
            EhCategoriesSheet(
                visible = true,
                title = stringResource(SYMR.strings.frong_page_categories),
                initialValue = value,
                onDismissRequest = { sheetOpen = false },
                onValueChange = {
                    sheetOpen = false
                    exhPreferences.exhEnabledCategories().set(it)
                },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.frong_page_categories),
            subtitle = stringResource(SYMR.strings.fromt_page_categories_summary),
            enabled = exhentaiEnabled,
            onClick = { sheetOpen = true },
        )
    }

    /** The same sync as in the Library's menu. */
    @Composable
    private fun syncNow(): Preference.PreferenceItem.TextPreference {
        val sync = rememberFavoritesSync()
        val status = sync.status
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.sync_favorites),
            subtitle = when (status) {
                is FavoritesSyncStatus.Processing,
                FavoritesSyncStatus.Initializing,
                -> stringResource(SYMR.strings.favorites_syncing)
                else -> null
            },
            enabled = status is FavoritesSyncStatus.Idle ||
                status is FavoritesSyncStatus.CompleteWithErrors ||
                status is FavoritesSyncStatus.BadLibraryState,
            onClick = sync.ask,
        )
    }

    @Composable
    private fun enhancedBrowse(exhPreferences: ExhPreferences) = Preference.PreferenceItem.SwitchPreference(
        preference = exhPreferences.enhancedEHentaiView(),
        title = stringResource(SYMR.strings.pref_enhanced_e_hentai_view),
        subtitle = stringResource(SYMR.strings.pref_enhanced_e_hentai_view_summary),
    )

    @Composable
    private fun watchedListDefaultState(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.exhWatchedListDefaultState(),
            title = stringResource(SYMR.strings.watched_list_default),
            subtitle = stringResource(SYMR.strings.watched_list_state_summary),
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun searchWatchedTags(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.ehSearchWatchedTags(),
            title = stringResource(MR.strings.tsuzuki_eh_search_watched),
            subtitle = stringResource(MR.strings.tsuzuki_eh_search_watched_summary),
            enabled = exhentaiEnabled,
        )
    }

    @Composable
    private fun imageQualityPreference(
        exhentaiEnabled: Boolean,
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.ListPreference<String> {
        return Preference.PreferenceItem.ListPreference(
            preference = exhPreferences.imageQuality(),
            entries = persistentMapOf(
                "auto" to stringResource(SYMR.strings.eh_image_quality_auto),
                "ovrs_2400" to stringResource(SYMR.strings.eh_image_quality_2400),
                "ovrs_1600" to stringResource(SYMR.strings.eh_image_quality_1600),
                "high" to stringResource(SYMR.strings.eh_image_quality_1280),
                "med" to stringResource(SYMR.strings.eh_image_quality_980),
                "low" to stringResource(SYMR.strings.eh_image_quality_780),
            ),
            title = stringResource(SYMR.strings.eh_image_quality_summary),
            subtitle = stringResource(SYMR.strings.eh_image_quality),
            enabled = exhentaiEnabled,
        )
    }


    @Composable
    private fun readOnlySync(exhPreferences: ExhPreferences): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.exhReadOnlySync(),
            title = stringResource(SYMR.strings.disable_favorites_uploading),
            subtitle = stringResource(SYMR.strings.disable_favorites_uploading_summary),
        )
    }

    @Composable
    private fun syncFavoriteNotes(): Preference.PreferenceItem.TextPreference {
        var dialogOpen by remember { mutableStateOf(false) }
        if (dialogOpen) {
            ConfirmSheet(
                visible = true,
                title = stringResource(SYMR.strings.show_favorite_sync_notes),
                message = stringResource(SYMR.strings.show_favorite_sync_notes_summary),
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = { dialogOpen = false },
                onDismissRequest = { dialogOpen = false },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.show_favorite_sync_notes),
            subtitle = stringResource(SYMR.strings.show_favorite_sync_notes_summary),
            onClick = { dialogOpen = true },
        )
    }

    @Composable
    private fun lenientSync(exhPreferences: ExhPreferences): Preference.PreferenceItem.SwitchPreference {
        return Preference.PreferenceItem.SwitchPreference(
            preference = exhPreferences.exhLenientSync(),
            title = stringResource(SYMR.strings.ignore_sync_errors),
            subtitle = stringResource(SYMR.strings.ignore_sync_errors_summary),
        )
    }

    @Composable
    private fun forceSyncReset(deleteFavoriteEntries: DeleteFavoriteEntries): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var dialogOpen by remember { mutableStateOf(false) }
        if (dialogOpen) {
            ConfirmSheet(
                visible = true,
                title = stringResource(SYMR.strings.favorites_sync_reset),
                message = stringResource(SYMR.strings.favorites_sync_reset_message),
                confirmLabel = stringResource(MR.strings.action_ok),
                destructive = true,
                onConfirm = {
                    dialogOpen = false
                    scope.launchNonCancellable {
                        try {
                            deleteFavoriteEntries.await()
                            withUIContext {
                                context.toast(context.stringResource(SYMR.strings.sync_state_reset))
                            }
                        } catch (e: Exception) {
                            logcat(LogPriority.ERROR, e)
                        }
                    }
                },
                onDismissRequest = { dialogOpen = false },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.force_sync_state_reset),
            subtitle = stringResource(SYMR.strings.force_sync_state_reset_summary),
            onClick = { dialogOpen = true },
        )
    }

    @Composable
    private fun updateCheckerFrequency(
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.ListPreference<Int> {
        val value by exhPreferences.exhAutoUpdateFrequency().collectAsState()
        val context = LocalContext.current
        return Preference.PreferenceItem.ListPreference(
            preference = exhPreferences.exhAutoUpdateFrequency(),
            entries = persistentMapOf(
                0 to stringResource(SYMR.strings.time_between_batches_never),
                1 to stringResource(SYMR.strings.time_between_batches_1_hour),
                2 to stringResource(SYMR.strings.time_between_batches_2_hours),
                3 to stringResource(SYMR.strings.time_between_batches_3_hours),
                6 to stringResource(SYMR.strings.time_between_batches_6_hours),
                12 to stringResource(SYMR.strings.time_between_batches_12_hours),
                24 to stringResource(SYMR.strings.time_between_batches_24_hours),
                48 to stringResource(SYMR.strings.time_between_batches_48_hours),
            ),
            title = stringResource(SYMR.strings.time_between_batches),
            subtitle = if (value == 0) {
                stringResource(SYMR.strings.time_between_batches_summary_1, stringResource(MR.strings.app_name))
            } else {
                stringResource(
                    SYMR.strings.time_between_batches_summary_2,
                    stringResource(MR.strings.app_name),
                    value,
                    EHentaiUpdateWorkerConstants.UPDATES_PER_ITERATION,
                )
            },
            onValueChanged = { interval ->
                EHentaiUpdateWorker.scheduleBackground(context, prefInterval = interval)
                true
            },
        )
    }

    @Composable
    private fun autoUpdateRequirements(
        exhPreferences: ExhPreferences,
    ): Preference.PreferenceItem.MultiSelectListPreference {
        val value by exhPreferences.exhAutoUpdateRequirements().collectAsState()
        val context = LocalContext.current
        return Preference.PreferenceItem.MultiSelectListPreference(
            preference = exhPreferences.exhAutoUpdateRequirements(),
            entries = persistentMapOf(
                DEVICE_ONLY_ON_WIFI to stringResource(MR.strings.connected_to_wifi),
                DEVICE_CHARGING to stringResource(MR.strings.charging),
            ),
            title = stringResource(SYMR.strings.auto_update_restrictions),
            subtitle = remember(value) {
                context.stringResource(
                    MR.strings.restrictions,
                    value.sorted()
                        .map {
                            when (it) {
                                DEVICE_ONLY_ON_WIFI -> context.stringResource(MR.strings.connected_to_wifi)
                                DEVICE_CHARGING -> context.stringResource(MR.strings.charging)
                                else -> it
                            }
                        }
                        .ifEmpty {
                            listOf(context.stringResource(MR.strings.none))
                        }
                        .joinToString(),
                )
            },
            onValueChanged = { restrictions ->
                EHentaiUpdateWorker.scheduleBackground(context, prefRestrictions = restrictions)
                true
            },
        )
    }

    @Composable
    private fun updaterStatistics(
        exhPreferences: ExhPreferences,
        getExhFavoriteMangaWithMetadata: GetExhFavoriteMangaWithMetadata,
        getFlatMetadataById: GetFlatMetadataById,
    ): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        var dialogOpen by remember { mutableStateOf(false) }
        if (dialogOpen) {
            val updateInfo by produceState<String?>(null) {
                value = withIOContext {
                    try {
                        val stats =
                            exhPreferences.exhAutoUpdateStats().get().nullIfBlank()?.let {
                                Json.decodeFromString<EHentaiUpdaterStats>(it)
                            }

                        val statsText = if (stats != null) {
                            context.stringResource(
                                SYMR.strings.gallery_updater_stats_text,
                                getRelativeTimeString(getRelativeTimeFromNow(stats.startTime.milliseconds), context),
                                stats.updateCount,
                                stats.possibleUpdates,
                            )
                        } else {
                            context.stringResource(SYMR.strings.gallery_updater_not_ran_yet)
                        }

                        val allMeta = getExhFavoriteMangaWithMetadata.await()
                            .mapNotNull {
                                getFlatMetadataById.await(it.id)
                                    ?.raise<EHentaiSearchMetadata>()
                            }

                        fun metaInRelativeDuration(duration: Duration): Int {
                            val durationMs = duration.inWholeMilliseconds
                            return allMeta.asSequence().filter {
                                System.currentTimeMillis() - it.lastUpdateCheck < durationMs
                            }.count()
                        }

                        statsText + "\n\n" + context.stringResource(
                            SYMR.strings.gallery_updater_stats_time,
                            metaInRelativeDuration(1.hours),
                            metaInRelativeDuration(6.hours),
                            metaInRelativeDuration(12.hours),
                            metaInRelativeDuration(1.days),
                            metaInRelativeDuration(2.days),
                            metaInRelativeDuration(7.days),
                            metaInRelativeDuration(30.days),
                            metaInRelativeDuration(365.days),
                        )
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Error loading gallery update info" }
                        ""
                    }
                }
            }
            if (updateInfo == null) {
                DetentSheet(
                    visible = true,
                    title = stringResource(SYMR.strings.gallery_updater_statistics_collection),
                    onDismissRequest = {},
                    centered = true,
                ) {
                    Text(
                        text = stringResource(SYMR.strings.gallery_updater_statistics_collection),
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                ConfirmSheet(
                    visible = true,
                    title = stringResource(SYMR.strings.gallery_updater_statistics),
                    message = updateInfo.orEmpty(),
                    confirmLabel = stringResource(MR.strings.action_ok),
                    onConfirm = { dialogOpen = false },
                    onDismissRequest = { dialogOpen = false },
                )
            }
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.show_updater_statistics),
            onClick = {
                dialogOpen = true
            },
        )
    }

    private fun getRelativeTimeFromNow(then: Duration): RelativeTime {
        val now = System.currentTimeMillis().milliseconds
        var period: Duration = now - then
        val relativeTime = RelativeTime()
        while (period > 0.milliseconds) {
            when {
                period >= 365.days -> {
                    (period.inWholeDays / 365).let {
                        relativeTime.years = it
                        period -= (it * 365).days
                    }
                    continue
                }
                period >= 30.days -> {
                    (period.inWholeDays / 30).let {
                        relativeTime.months = it
                        period -= (it * 30).days
                    }
                }
                period >= 7.days -> {
                    (period.inWholeDays / 7).let {
                        relativeTime.weeks = it
                        period -= (it * 7).days
                    }
                }
                period >= 1.days -> {
                    period.inWholeDays.let {
                        relativeTime.days = it
                        period -= it.days
                    }
                }
                period >= 1.hours -> {
                    period.inWholeHours.let {
                        relativeTime.hours = it
                        period -= it.hours
                    }
                }
                period >= 1.minutes -> {
                    period.inWholeMinutes.let {
                        relativeTime.minutes = it
                        period -= it.minutes
                    }
                }
                period >= 1.seconds -> {
                    period.inWholeSeconds.let {
                        relativeTime.seconds = it
                        period -= it.seconds
                    }
                }
                else -> {
                    relativeTime.milliseconds = period.inWholeMilliseconds
                    period = Duration.ZERO
                }
            }
        }
        return relativeTime
    }

    private fun getRelativeTimeString(relativeTime: RelativeTime, context: Context): String {
        return relativeTime.years?.let { context.pluralStringResource(SYMR.plurals.humanize_year, it.toInt(), it) }
            ?: relativeTime.months?.let {
                context.pluralStringResource(SYMR.plurals.humanize_month, it.toInt(), it)
            }
            ?: relativeTime.weeks?.let { context.pluralStringResource(SYMR.plurals.humanize_week, it.toInt(), it) }
            ?: relativeTime.days?.let { context.pluralStringResource(SYMR.plurals.humanize_day, it.toInt(), it) }
            ?: relativeTime.hours?.let { context.pluralStringResource(SYMR.plurals.humanize_hour, it.toInt(), it) }
            ?: relativeTime.minutes?.let {
                context.pluralStringResource(SYMR.plurals.humanize_minute, it.toInt(), it)
            }
            ?: relativeTime.seconds?.let {
                context.pluralStringResource(SYMR.plurals.humanize_second, it.toInt(), it)
            }
            ?: context.stringResource(SYMR.strings.humanize_fallback)
    }

    data class RelativeTime(
        var years: Long? = null,
        var months: Long? = null,
        var weeks: Long? = null,
        var days: Long? = null,
        var hours: Long? = null,
        var minutes: Long? = null,
        var seconds: Long? = null,
        var milliseconds: Long? = null,
    )
}

/**
 * Tsuzuki-styled counterpart of upstream ConfigureExhDialog: warns once, then uploads the
 * app's gallery preferences into the e-hentai/exhentai account settings profile.
 */
@Composable
internal fun ExhConfigureDialog(run: Boolean, onRunning: () -> Unit) {
    val exhPreferences = remember {
        Injekt.get<ExhPreferences>()
    }
    val context = LocalContext.current
    var warnSheetOpen by remember { mutableStateOf(false) }
    var configureSheetOpen by remember { mutableStateOf(false) }
    var configureFailed by remember { mutableStateOf<Exception?>(null) }

    LaunchedEffect(run) {
        if (run) {
            if (exhPreferences.exhShowSettingsUploadWarning().get()) {
                warnSheetOpen = true
            } else {
                configureSheetOpen = true
            }
            onRunning()
        }
    }

    if (warnSheetOpen) {
        ConfirmSheet(
            visible = true,
            title = stringResource(SYMR.strings.settings_profile_note),
            message = stringResource(SYMR.strings.settings_profile_note_message),
            confirmLabel = stringResource(MR.strings.action_ok),
            onConfirm = {
                exhPreferences.exhShowSettingsUploadWarning().set(false)
                warnSheetOpen = false
                configureSheetOpen = true
            },
            onDismissRequest = { warnSheetOpen = false },
        )
    }
    if (configureSheetOpen) {
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO + NonCancellable) {
                try {
                    delay(0.2.seconds)
                    EHConfigurator(context).configureAll()
                    withContext(Dispatchers.Main) {
                        context.toast(context.stringResource(SYMR.strings.eh_settings_successfully_uploaded))
                    }
                } catch (e: Exception) {
                    configureFailed = e
                    xLogE("Configuration error!", e)
                } finally {
                    configureSheetOpen = false
                }
            }
        }
        DetentSheet(
            visible = true,
            title = stringResource(SYMR.strings.eh_settings_uploading_to_server),
            onDismissRequest = {},
            centered = true,
        ) {
            Text(
                text = stringResource(SYMR.strings.eh_settings_uploading_to_server_message),
                modifier = Modifier.padding(24.dp),
            )
        }
    }
    configureFailed?.let { failure ->
        ConfirmSheet(
            visible = true,
            title = stringResource(SYMR.strings.eh_settings_configuration_failed),
            message = stringResource(
                SYMR.strings.eh_settings_configuration_failed_message,
                failure.message.orEmpty(),
            ),
            confirmLabel = stringResource(MR.strings.action_ok),
            onConfirm = { configureFailed = null },
            onDismissRequest = { configureFailed = null },
        )
    }
}

@Composable
private fun EhThresholdSheet(
    visible: Boolean,
    title: String,
    initialValue: Int,
    valueRange: IntRange,
    outsideRangeError: String,
    summary: String,
    onDismissRequest: () -> Unit,
    onValueChange: (Int) -> Unit,
) {
    TextEntrySheet(
        visible = visible,
        title = title,
        initialValue = initialValue.toString(),
        confirmLabel = stringResource(MR.strings.action_ok),
        errorText = outsideRangeError,
        supportsConfirm = { input ->
            input.toIntOrNull()?.let { it in valueRange } ?: false
        },
        onConfirm = { input ->
            val parsed = input.toIntOrNull()
            if (parsed != null && parsed in valueRange) {
                onValueChange(parsed)
                true
            } else {
                false
            }
        },
        onDismissRequest = onDismissRequest,
        message = summary,
    )
}

/** Language filtering sheet: 17 rows of original/translated/rewrite choices. */
@Composable
private fun EhLanguagesSheet(
    visible: Boolean,
    title: String,
    initialValue: String,
    onDismissRequest: () -> Unit,
    onValueChange: (String) -> Unit,
) {
    val state = remember(initialValue) { EhLanguageDialogState(initialValue) }
    DetentSheet(
        visible = visible,
        title = title,
        onDismissRequest = onDismissRequest,
    ) {
        Text(
            text = "Check languages to exclude. Left to right: original, translated, rewrite.",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        state.names.forEachIndexed { index, name ->
            val row = state.rows[index]
            EhLanguageRowRow(
                name = name,
                row = row,
                originalEnabled = index != 0,
            )
        }
        GroupedRow(
            title = stringResource(MR.strings.action_save),
            onClick = {
                onValueChange(state.toPreference())
            },
        )
    }
}

@Composable
private fun EhLanguageRowRow(
    name: String,
    row: EhLanguageRow,
    originalEnabled: Boolean,
) {
    GroupedRow(
        title = name,
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                dev.errnolink.tsuzuki.designsystem.TsuzukiCheckbox(
                    checked = row.originalEnabled,
                    modifier = Modifier.semantics { contentDescription = "$name, original" },
                    enabled = originalEnabled,
                    onCheckedChange = if (originalEnabled) {
                        { row.originalEnabled = it }
                    } else {
                        null
                    },
                )
                dev.errnolink.tsuzuki.designsystem.TsuzukiCheckbox(
                    checked = row.translatedEnabled,
                    modifier = Modifier.semantics { contentDescription = "$name, translated" },
                    onCheckedChange = { row.translatedEnabled = it },
                )
                dev.errnolink.tsuzuki.designsystem.TsuzukiCheckbox(
                    checked = row.rewriteEnabled,
                    modifier = Modifier.semantics { contentDescription = "$name, rewrite" },
                    onCheckedChange = { row.rewriteEnabled = it },
                )
            }
        },
    )
}

internal class EhLanguageRow(originalEnabled: Boolean, translatedEnabled: Boolean, rewriteEnabled: Boolean) {
    var originalEnabled by mutableStateOf(originalEnabled)
    var translatedEnabled by mutableStateOf(translatedEnabled)
    var rewriteEnabled by mutableStateOf(rewriteEnabled)
}

/** 17 rows of original/translated/rewrite choices; Japanese "original" is not selectable. */
internal class EhLanguageDialogState(preference: String) {
    val names = listOf(
        "Japanese",
        "English",
        "Chinese",
        "Dutch",
        "French",
        "German",
        "Hungarian",
        "Italian",
        "Korean",
        "Polish",
        "Portuguese",
        "Russian",
        "Spanish",
        "Thai",
        "Vietnamese",
        "N/A",
        "Other",
    )

    val rows: List<EhLanguageRow> = preference.lines().let { saved ->
        names.indices.map { index ->
            val cols = saved.getOrNull(index).orEmpty().split("*")
            EhLanguageRow(
                originalEnabled = cols.getOrNull(0).toBoolean(),
                translatedEnabled = cols.getOrNull(1).toBoolean(),
                rewriteEnabled = cols.getOrNull(2).toBoolean(),
            )
        }
    }

    fun toPreference() = rows.joinToString("\n") { row ->
        listOf(
            row.originalEnabled,
            row.translatedEnabled,
            row.rewriteEnabled,
        ).joinToString("*") { it.toString() }
    }
}

/** Front-page categories sheet (10 gallery categories). */
@Composable
private fun EhCategoriesSheet(
    visible: Boolean,
    title: String,
    initialValue: String,
    onDismissRequest: () -> Unit,
    onValueChange: (String) -> Unit,
) {
    val state = remember(initialValue) { EhCategoriesState(initialValue) }
    val labels = listOf(
        "Doujinshi",
        "Manga",
        "Artist CG",
        "Game CG",
        "Western",
        "Non-H",
        "Image Set",
        "Cosplay",
        "Asian Porn",
        "Misc",
    )
    DetentSheet(
        visible = visible,
        title = title,
        onDismissRequest = onDismissRequest,
    ) {
        labels.forEachIndexed { index, label ->
            val enabled = index < state.enabled.size
            GroupedRow(
                title = label,
                checked = enabled && state.enabled[index],
                onCheckedChange = { if (enabled) state.toggle(index) },
            )
        }
        GroupedRow(
            title = stringResource(MR.strings.action_save),
            onClick = {
                onValueChange(state.toPreference())
            },
        )
    }
}

internal class EhCategoriesState(preference: String) {
    // The stored preference encodes DISABLED categories (upstream quirk).
    val enabled = preference.split(",").map { !it.toBoolean() }.toMutableStateList()

    fun toggle(index: Int) {
        enabled[index] = !enabled[index]
    }

    fun toPreference() = enabled.joinToString(separator = ",") { (!it).toString() }
}
