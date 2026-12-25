package dev.errnolink.tsuzuki.ui.settings
import androidx.activity.compose.rememberLauncherForActivityResult

import eu.kanade.presentation.more.settings.screen.SearchableSettings

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.data.merge.store.MergeConversionStart
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.system.ExitHistory
import dev.errnolink.tsuzuki.system.timeText
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.debug.DebugInfoScreen
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.MetadataUpdateJob
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.PREF_DOH_360
import eu.kanade.tachiyomi.network.PREF_DOH_ADGUARD
import eu.kanade.tachiyomi.network.PREF_DOH_ALIDNS
import eu.kanade.tachiyomi.network.PREF_DOH_CLOUDFLARE
import eu.kanade.tachiyomi.network.PREF_DOH_CONTROLD
import eu.kanade.tachiyomi.network.PREF_DOH_DNSPOD
import eu.kanade.tachiyomi.network.PREF_DOH_GOOGLE
import eu.kanade.tachiyomi.network.PREF_DOH_MULLVAD
import eu.kanade.tachiyomi.network.PREF_DOH_NJALLA
import eu.kanade.tachiyomi.network.PREF_DOH_QUAD101
import eu.kanade.tachiyomi.network.PREF_DOH_QUAD9
import eu.kanade.tachiyomi.network.PREF_DOH_SHECAN
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.isReleaseBuildType
import eu.kanade.tachiyomi.util.system.isShizukuInstalled
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.toast
import exh.debug.SettingsDebugScreen
import exh.log.EHLogLevel
import exh.pref.DelegateSourcePreferences
import exh.source.ExhPreferences
import exh.util.toAnnotatedString
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.Headers
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetAllManga
import tachiyomi.domain.manga.interactor.ResetViewerFlags
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

object TsuzukiSettingsAdvancedScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiSettingsAdvancedScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_advanced


    @Composable
    override fun Content() = TsuzukiPreferenceContent()
val prefKeys: Set<String> = setOf(
        "pref_hardware_bitmap_threshold",
        "pref_display_profile_key",
        "redact_sensitive_headers",
        "doh_provider",
        "default_user_agent",
        "eh_is_hentai_enabled",
        "eh_enable_source_blacklist",
        "download_include_chapter_url_hash",
    )

    @Composable
    override fun getPreferences(): List<Preference> {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val networkPreferences = remember { Injekt.get<NetworkPreferences>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        // SY -->
        val downloadPreferences = remember { Injekt.get<DownloadPreferences>() }
        // SY <--

        val exits = remember { ExitHistory(context, Injekt.get()).list() }
        var showExits by rememberSaveable { mutableStateOf(false) }
        ExitHistorySheet(visible = showExits, exits = exits, onDismissRequest = { showExits = false })

        val troubleshooting = newGroup(
            title = "Troubleshoot",
            items = listOfNotNull(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_dump_crash_logs),
                    subtitle = stringResource(MR.strings.pref_dump_crash_logs_summary),
                    onClick = {
                        scope.launch {
                            CrashLogUtil(context).dumpLogs()
                        }
                    },
                ),
                if (ExitHistory.isSupported) {
                    val latest = exits.firstOrNull()
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.tsuzuki_exit_history),
                        subtitle = latest?.let { "${stringResource(it.kind.label)}, ${it.timeText(context)}" }
                            ?: stringResource(MR.strings.tsuzuki_exit_history_none),
                        onClick = if (latest != null) ({ showExits = true }) else null,
                    )
                } else {
                    null
                },
                if (!isReleaseBuildType) {
                    Preference.PreferenceItem.TextPreference(
                        title = "Share performance log",
                        subtitle = "Share the latest startup and scroll timeline trace",
                        onClick = {
                            scope.launch {
                                dev.errnolink.tsuzuki.perf.PerfTimelineTracer.shareLatestLog(context)
                            }
                        },
                    )
                } else {
                    null
                },
                if (EHLogLevel.isExtraLogging()) {
                    Preference.PreferenceItem.SwitchPreference(
                        preference = networkPreferences.redactSensitiveHeaders(),
                        title = stringResource(MR.strings.tsuzuki_redact_sensitive_headers),
                        subtitle = stringResource(MR.strings.tsuzuki_redact_sensitive_headers_summary),
                        onValueChanged = {
                            context.toast(MR.strings.requires_app_restart)
                            true
                        },
                    )
                } else {
                    null
                },
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_debug_info),
                    onClick = { navigator.push(DebugInfoScreen()) },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_manage_notifications),
                    onClick = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        }
                        context.startActivity(intent)
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_onboarding_guide),
                    onClick = { navigator.push(OnboardingScreen()) },
                ),
            ),
        )

        val debugOnlyGroups =
            // SY -->
            if (!isReleaseBuildType) listOf(getDeveloperToolsGroup()) else emptyList()
        // SY <--
        return listOf(
            troubleshooting,
            getBackgroundActivityGroup(),
            getNetworkGroup(networkPreferences = networkPreferences),
            getDataGroup(),
            getLibraryGroup(libraryPreferences = libraryPreferences),
            getReaderDownloadTuningGroup(
                basePreferences = basePreferences,
                downloadPreferences = downloadPreferences,
            ),
            getExtensionsGroup(basePreferences = basePreferences),
        ) + debugOnlyGroups
    }

    // SY ->
    // R4: the 3-row reader tail and 1-row downloads tail share one tuning group.
    @Composable
    private fun getReaderDownloadTuningGroup(
        basePreferences: BasePreferences,
        downloadPreferences: DownloadPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val chooseColorProfile = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            uri?.let {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, flags)
                basePreferences.displayProfile().set(uri.toString())
            }
        }
        val displayProfileName = remember {
            val uri = basePreferences.displayProfile().get()
            when {
                uri.isBlank() -> null
                else ->
                    runCatching {
                        context.contentResolver
                            .query(uri.toUri(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull() ?: "Custom profile"
            }
        }
        return Preference.PreferenceGroup(
            title = "Reader & downloads tuning",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = basePreferences.hardwareBitmapThreshold(),
                    entries = GLUtil.CUSTOM_TEXTURE_LIMIT_OPTIONS
                        .mapIndexed { index, option ->
                            val display = if (index == 0) {
                                stringResource(MR.strings.pref_hardware_bitmap_threshold_default, option)
                            } else {
                                option.toString()
                            }
                            option to display
                        }
                        .toMap()
                        .toImmutableMap(),
                    title = "Bitmap memory limit",
                    subtitleProvider = { value, options ->
                        stringResource(MR.strings.pref_hardware_bitmap_threshold_summary, options[value].orEmpty())
                    },
                    enabled = !ImageUtil.HARDWARE_BITMAP_UNSUPPORTED &&
                        GLUtil.DEVICE_TEXTURE_LIMIT > GLUtil.SAFE_TEXTURE_LIMIT,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_display_profile),
                    subtitle = displayProfileName,
                    onClick = {
                        chooseColorProfile.launch(arrayOf("*/*"))
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.includeChapterUrlHash(),
                    title = stringResource(SYMR.strings.pref_include_chapter_url_hash),
                    subtitle = stringResource(SYMR.strings.pref_include_chapter_url_hash_desc),
                ),
            ),
        )
    }
    // <- SY

    @Composable
    private fun getBackgroundActivityGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current

        return Preference.PreferenceGroup(
            title = "Background & battery",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_disable_battery_optimization),
                    subtitle = stringResource(MR.strings.pref_disable_battery_optimization_summary),
                    onClick = {
                        val packageName: String = context.packageName
                        if (!context.powerManager.isIgnoringBatteryOptimizations(packageName)) {
                            try {
                                @SuppressLint("BatteryLife")
                                val intent = Intent().apply {
                                    action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                                    data = "package:$packageName".toUri()
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                context.toast(MR.strings.battery_optimization_setting_activity_not_found)
                            }
                        } else {
                            context.toast(MR.strings.battery_optimization_disabled)
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = "Don't kill my app!",
                    subtitle = stringResource(MR.strings.about_dont_kill_my_app),
                    onClick = { uriHandler.openUri("https://dontkillmyapp.com/") },
                ),
            ),
        )
    }

    @Composable
    private fun getDataGroup(): Preference.PreferenceGroup {
        val navigator = LocalNavigator.currentOrThrow

        return Preference.PreferenceGroup(
            title = "Data cleanup",
            preferenceItems = listOfNotNull(
                mergeUpdateRow(),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_clear_database),
                    subtitle = stringResource(MR.strings.pref_clear_database_summary),
                    onClick = { navigator.push(TsuzukiClearDatabaseScreen()) },
                ),
            ).toImmutableList(),
        )
    }

    /** Only there while merged titles in the old form are left. */
    @Composable
    private fun mergeUpdateRow(): Preference.PreferenceItem.TextPreference? {
        if (!MergeStoreSwitch.ENABLED) return null
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val start = remember { MergeConversionStart(context.applicationContext) }
        val progress by MergeConversionStart.progress.collectAsState()
        val waiting by produceState(0, progress == null) { value = start.waiting() }
        var ask by rememberSaveable { mutableStateOf(false) }
        MergeUpdateSheet(
            visible = ask,
            onConfirm = {
                ask = false
                scope.updateMergedTitles(context.applicationContext)
            },
            onDismissRequest = { ask = false },
        )
        if (waiting == 0 && progress == null) return null
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.tsuzuki_merge_update),
            subtitle = progress?.let {
                if (it.at == 0) stringResource(MR.strings.creating_backup) else stringResource(MR.strings.tsuzuki_merge_update_at, it.at, it.of)
            } ?: pluralStringResource(MR.plurals.tsuzuki_merge_update_left, waiting, waiting),
            enabled = progress == null,
            onClick = { ask = true },
        )
    }

    @Composable
    private fun getNetworkGroup(
        networkPreferences: NetworkPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val networkHelper = remember { Injekt.get<NetworkHelper>() }

        val userAgentPref = networkPreferences.defaultUserAgent()
        val userAgent by userAgentPref.collectAsState()
        val clearCookiesLabel = stringResource(MR.strings.pref_clear_cookies)
        val clearWebViewLabel = stringResource(MR.strings.pref_clear_webview_data)
        var confirmNetworkAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

        confirmNetworkAction?.let { (actionTitle, action) ->
            ConfirmSheet(
                visible = true,
                title = actionTitle,
                message = stringResource(MR.strings.tsuzuki_clear_confirm_desc),
                confirmLabel = actionTitle,
                destructive = true,
                onConfirm = action,
                onDismissRequest = { confirmNetworkAction = null },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_network),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.TextPreference(
                    title = clearCookiesLabel,
                    onClick = {
                        confirmNetworkAction = clearCookiesLabel to {
                            networkHelper.cookieJar.removeAll()
                            context.toast(MR.strings.cookies_cleared)
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = clearWebViewLabel,
                    onClick = {
                        confirmNetworkAction = clearWebViewLabel to {
                            try {
                                WebView(context).run {
                                    setDefaultSettings()
                                    clearCache(true)
                                    clearFormData()
                                    clearHistory()
                                    clearSslPreferences()
                                }
                                WebStorage.getInstance().deleteAllData()
                                context.applicationInfo?.dataDir?.let {
                                    File("$it/app_webview/").deleteRecursively()
                                }
                                context.toast(MR.strings.webview_data_deleted)
                            } catch (e: Throwable) {
                                logcat(LogPriority.ERROR, e)
                                context.toast(MR.strings.cache_delete_error)
                            }
                        }
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = networkPreferences.dohProvider(),
                    entries = persistentMapOf(
                        -1 to stringResource(MR.strings.disabled),
                        PREF_DOH_CLOUDFLARE to "Cloudflare",
                        PREF_DOH_GOOGLE to "Google",
                        PREF_DOH_ADGUARD to "AdGuard",
                        PREF_DOH_QUAD9 to "Quad9",
                        PREF_DOH_ALIDNS to "AliDNS",
                        PREF_DOH_DNSPOD to "DNSPod",
                        PREF_DOH_360 to "360",
                        PREF_DOH_QUAD101 to "Quad 101",
                        PREF_DOH_MULLVAD to "Mullvad",
                        PREF_DOH_CONTROLD to "Control D",
                        PREF_DOH_NJALLA to "Njalla",
                        PREF_DOH_SHECAN to "Shecan",
                    ),
                    title = stringResource(MR.strings.pref_dns_over_https),
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = userAgentPref,
                    title = stringResource(MR.strings.pref_user_agent_string),
                    onValueChanged = {
                        try {
                            // OkHttp checks for valid values internally
                            Headers.Builder().add("User-Agent", it)
                            context.toast(MR.strings.requires_app_restart)
                        } catch (_: IllegalArgumentException) {
                            context.toast(MR.strings.error_user_agent_string_invalid)
                            return@EditTextPreference false
                        }
                        true
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_reset_user_agent_string),
                    enabled = remember(userAgent) { userAgent != userAgentPref.defaultValue() },
                    onClick = {
                        userAgentPref.delete()
                        context.toast(MR.strings.requires_app_restart)
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getLibraryGroup(
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val resetFlagsLabel = stringResource(MR.strings.pref_reset_viewer_flags)
        var confirmResetFlags by rememberSaveable { mutableStateOf(false) }

        if (confirmResetFlags) {
            ConfirmSheet(
                visible = true,
                title = resetFlagsLabel,
                message = stringResource(MR.strings.tsuzuki_clear_confirm_desc),
                confirmLabel = resetFlagsLabel,
                destructive = true,
                onConfirm = {
                    scope.launchNonCancellable {
                        val success = Injekt.get<ResetViewerFlags>().await()
                        withUIContext {
                            val message = if (success) {
                                MR.strings.pref_reset_viewer_flags_success
                            } else {
                                MR.strings.pref_reset_viewer_flags_error
                            }
                            context.toast(message)
                        }
                    }
                },
                onDismissRequest = { confirmResetFlags = false },
            )
        }

        return Preference.PreferenceGroup(
            title = "Library maintenance",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_refresh_library_covers),
                    onClick = { scope.launchNonCancellable { MetadataUpdateJob.startNow(context) } },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = resetFlagsLabel,
                    subtitle = stringResource(MR.strings.pref_reset_viewer_flags_summary),
                    onClick = { confirmResetFlags = true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.updateMangaTitles(),
                    title = stringResource(MR.strings.pref_update_library_manga_titles),
                    subtitle = stringResource(MR.strings.pref_update_library_manga_titles_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.disallowNonAsciiFilenames(),
                    title = stringResource(MR.strings.pref_disallow_non_ascii_filenames),
                    subtitle = stringResource(MR.strings.pref_disallow_non_ascii_filenames_details),
                ),
            ),
        )
    }

    // SY ->
    @Composable
    private fun getExtensionsGroup(
        basePreferences: BasePreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val uriHandler = LocalUriHandler.current
        val extensionInstallerPref = basePreferences.extensionInstaller()
        var shizukuMissing by rememberSaveable { mutableStateOf(false) }
        val trustExtension = remember { Injekt.get<TrustExtension>() }

        if (shizukuMissing) {
            val dismiss = { shizukuMissing = false }
            ConfirmSheet(
                visible = true,
                title = stringResource(MR.strings.ext_installer_shizuku),
                message = stringResource(MR.strings.ext_installer_shizuku_unavailable_dialog),
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = {
                    uriHandler.openUri("https://shizuku.rikka.app/download")
                },
                onDismissRequest = dismiss,
            )
        }
        val extensionRows = listOfNotNull(
            Preference.PreferenceItem.SwitchPreference(
                preference = remember { Injekt.get<ExhPreferences>() }.isHentaiEnabled(),
                title = stringResource(SYMR.strings.toggle_hentai_features),
                subtitle = stringResource(SYMR.strings.toggle_hentai_features_summary),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = extensionInstallerPref,
                entries = extensionInstallerPref.entries
                    .filter {
                        // TODO: allow private option in stable versions once URL handling is more fleshed out
                        if (isReleaseBuildType) {
                            it != BasePreferences.ExtensionInstaller.PRIVATE
                        } else {
                            true
                        }
                    }
                    .associateWith { stringResource(it.titleRes) }
                    .toImmutableMap(),
                title = stringResource(MR.strings.ext_installer_pref),
                onValueChanged = {
                    if (it == BasePreferences.ExtensionInstaller.SHIZUKU &&
                        !context.isShizukuInstalled
                    ) {
                        shizukuMissing = true
                        false
                    } else {
                        true
                    }
                },
            ),
            // KMK -->
            if (!isReleaseBuildType) {
                Preference.PreferenceItem.InfoPreference(stringResource(KMR.strings.pref_private_installer_warning))
            } else {
                null
            },
            // KMK <--
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.ext_revoke_trust),
                onClick = {
                    trustExtension.revokeAll()
                    context.toast(MR.strings.requires_app_restart)
                },
            ),
        )
        return newGroup(
            title = stringResource(MR.strings.label_extensions),
            items = extensionRows,
        )
    }

    @Composable
    private fun getDeveloperToolsGroup(): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
        val exhPreferences = remember { Injekt.get<ExhPreferences>() }
        val delegateSourcePreferences = remember { Injekt.get<DelegateSourcePreferences>() }
        return Preference.PreferenceGroup(
            title = "Developer tools",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = sourcePreferences.enableSourceBlacklist(),
                    title = stringResource(SYMR.strings.enable_source_blacklist),
                    subtitle = stringResource(
                        SYMR.strings.enable_source_blacklist_summary,
                        stringResource(MR.strings.app_name),
                    ),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = delegateSourcePreferences.delegateSources(),
                    title = stringResource(SYMR.strings.toggle_delegated_sources),
                    subtitle = stringResource(
                        SYMR.strings.toggle_delegated_sources_summary,
                        stringResource(MR.strings.app_name),
                        AndroidSourceManager.DELEGATED_SOURCES.map { it.sourceName }.distinct()
                            .joinToString(),
                    ),
                ),
                Preference.PreferenceItem.ListPreference(
                    // KMK -->
                    preference = exhPreferences.logLevel(isDebugBuildType),
                    // KMK <--
                    entries = EHLogLevel.entries.mapIndexed { index, ehLogLevel ->
                        index to "${context.stringResource(ehLogLevel.nameRes)} (${
                            context.stringResource(ehLogLevel.description)
                        })"
                    }.toMap().toImmutableMap(),
                    title = stringResource(SYMR.strings.log_level),
                    subtitle = stringResource(SYMR.strings.log_level_summary),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(SYMR.strings.open_debug_menu),
                    subtitle = remember {
                        HtmlCompat.fromHtml(
                            context.stringResource(SYMR.strings.open_debug_menu_summary),
                            HtmlCompat.FROM_HTML_MODE_COMPACT,
                        ).toAnnotatedString()
                    },
                    onClick = { navigator.push(SettingsDebugScreen()) },
                ),
            ),
        )
    }

    // SY <--
}
