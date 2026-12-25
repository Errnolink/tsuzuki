package dev.errnolink.tsuzuki.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastMap
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.more.settings.screen.getCategoriesLabel
import eu.kanade.presentation.more.settings.widget.TriStateListDialog
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.storage.service.StorageManager.Companion.allowAccessStorage
import tachiyomi.domain.storage.service.StorageManager.Companion.directoryAccessible
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object TsuzukiSettingsDownloadScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiSettingsDownloadScreen

    override val displayName = "Downloads & storage"

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_downloads

    @Composable
    override fun Content() = TsuzukiPreferenceContent()

    val prefKeys: Set<String> = setOf(
        "pref_download_only_over_wifi_key",
        "save_chapter_as_cbz",
        "split_tall_images",
        "download_parallel_source_limit",
        "download_parallel_page_limit",
        "pref_remove_after_marked_as_read_key",
        "remove_after_read_slots",
        "pref_remove_bookmarked",
        "remove_exclude_categories",
        "download_new",
        "download_new_unread_chapters_only",
        "download_new_categories",
        "auto_download_while_reading",
        "download_cache_renew_interval",
        "storage_dir",
        "auto_clear_chapter_cache",
    )

    @Composable
    override fun getPreferences(): List<Preference> {
        val getCategories = remember { Injekt.get<GetCategories>() }
        val allCategories by getCategories.subscribe().collectAsState(initial = emptyList())
        val downloadPreferences = remember { Injekt.get<DownloadPreferences>() }

        return listOf(
            rules(downloadPreferences),
            autoDownload(downloadPreferences, allCategories),
            downloadAhead(downloadPreferences),
            autoDelete(downloadPreferences, allCategories),
            storage(downloadPreferences),
        )
    }

    @Composable
    private fun rules(downloadPreferences: DownloadPreferences): Preference.PreferenceGroup {
        val parallelSourceLimit by downloadPreferences.parallelSourceLimit().collectAsState()
        val parallelPageLimit by downloadPreferences.parallelPageLimit().collectAsState()

        return Preference.PreferenceGroup(
            title = "Download rules",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.downloadOnlyOverWifi(),
                    title = "Download only on Wi-Fi",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.saveChaptersAsCBZ(),
                    title = stringResource(MR.strings.save_chapter_as_cbz),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.splitTallImages(),
                    title = stringResource(MR.strings.split_tall_images),
                    subtitle = stringResource(MR.strings.split_tall_images_summary),
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = parallelSourceLimit,
                    valueRange = 1..10,
                    title = stringResource(MR.strings.pref_download_concurrent_sources),
                    onValueChanged = { downloadPreferences.parallelSourceLimit().set(it) },
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = parallelPageLimit,
                    valueRange = 1..15,
                    title = stringResource(MR.strings.pref_download_concurrent_pages),
                    subtitle = stringResource(MR.strings.pref_download_concurrent_pages_summary),
                    onValueChanged = { downloadPreferences.parallelPageLimit().set(it) },
                ),
            ),
        )
    }

    @Composable
    private fun autoDownload(
        downloadPreferences: DownloadPreferences,
        allCategories: List<Category>,
    ): Preference.PreferenceGroup {
        val downloadNewChaptersPref = downloadPreferences.downloadNewChapters()
        val downloadNewUnreadChaptersOnlyPref = downloadPreferences.downloadNewUnreadChaptersOnly()
        val downloadNewChapterCategoriesPref = downloadPreferences.downloadNewChapterCategories()
        val downloadNewChapterCategoriesExcludePref = downloadPreferences.downloadNewChapterCategoriesExclude()

        val downloadNewChapters by downloadNewChaptersPref.collectAsState()

        val included by downloadNewChapterCategoriesPref.collectAsState()
        val excluded by downloadNewChapterCategoriesExcludePref.collectAsState()
        var showDialog by rememberSaveable { mutableStateOf(false) }
        if (showDialog) {
            TriStateListDialog(
                title = stringResource(MR.strings.categories),
                message = stringResource(MR.strings.pref_download_new_categories_details),
                items = allCategories,
                initialChecked = included.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                initialInversed = excluded.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                itemLabel = { it.visualName },
                onDismissRequest = { showDialog = false },
                onValueChanged = { newIncluded, newExcluded ->
                    downloadNewChapterCategoriesPref.set(newIncluded.fastMap { it.id.toString() }.toSet())
                    downloadNewChapterCategoriesExcludePref.set(newExcluded.fastMap { it.id.toString() }.toSet())
                    showDialog = false
                },
            )
        }

        return Preference.PreferenceGroup(
            title = "Auto-download",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewChaptersPref,
                    title = stringResource(MR.strings.pref_download_new),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewUnreadChaptersOnlyPref,
                    title = stringResource(MR.strings.pref_download_new_unread_chapters_only),
                    enabled = downloadNewChapters,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.categories),
                    subtitle = getCategoriesLabel(
                        allCategories = allCategories,
                        included = included,
                        excluded = excluded,
                    ),
                    enabled = downloadNewChapters,
                    onClick = { showDialog = true },
                ),
            ),
        )
    }

    @Composable
    private fun downloadAhead(
        downloadPreferences: DownloadPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Download ahead",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.autoDownloadWhileReading(),
                    entries = listOf(0, 2, 3, 5, 10)
                        .associateWith {
                            if (it == 0) {
                                stringResource(MR.strings.disabled)
                            } else {
                                pluralStringResource(MR.plurals.next_unread_chapters, count = it, it)
                            }
                        }
                        .toImmutableMap(),
                    title = stringResource(MR.strings.auto_download_while_reading),
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.download_ahead_info)),
            ),
        )
    }

    @Composable
    private fun autoDelete(
        downloadPreferences: DownloadPreferences,
        categories: List<Category>,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Auto-delete",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeAfterMarkedAsRead(),
                    title = "Delete chapters you mark as read",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.removeAfterReadSlots(),
                    entries = persistentMapOf(
                        -1 to stringResource(MR.strings.disabled),
                        0 to stringResource(MR.strings.last_read_chapter),
                        1 to stringResource(MR.strings.second_to_last),
                        2 to stringResource(MR.strings.third_to_last),
                        3 to stringResource(MR.strings.fourth_to_last),
                        4 to stringResource(MR.strings.fifth_to_last),
                    ),
                    title = "Delete after finishing",
                    subtitle = "Deletes downloaded chapters as you read on — %s is the one removed",
                    // The sentence is for the search; the row names the choice alone.
                    subtitleProvider = { value, entries -> entries[value] },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeBookmarkedChapters(),
                    title = "Also delete bookmarked chapters",
                ),
                getExcludedCategoriesPreference(
                    downloadPreferences = downloadPreferences,
                    categories = { categories },
                ),
            ),
        )
    }

    @Composable
    private fun getExcludedCategoriesPreference(
        downloadPreferences: DownloadPreferences,
        categories: () -> List<Category>,
    ): Preference.PreferenceItem.MultiSelectListPreference {
        return Preference.PreferenceItem.MultiSelectListPreference(
            preference = downloadPreferences.removeExcludeCategories(),
            entries = categories()
                .associate { it.id.toString() to it.visualName }
                .toImmutableMap(),
            title = stringResource(MR.strings.pref_remove_exclude_categories),
        )
    }

    @Composable
    private fun storage(downloadPreferences: DownloadPreferences): Preference.PreferenceGroup {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val storagePreferences = remember { Injekt.get<StoragePreferences>() }

        val chapterCache = remember { Injekt.get<ChapterCache>() }
        var cacheReadableSizeSema by remember { mutableIntStateOf(0) }
        val cacheReadableSize = remember(cacheReadableSizeSema) { chapterCache.readableSize }
        val storagePref = storagePreferences.baseStorageDirectory()
        val storageDir by storagePref.collectAsState()
        val locationValid = remember(storageDir) { directoryAccessible(context, storageDir) }
        val displayPath = remember(storageDir) {
            UniFile.fromUri(context, storageDir.toUri())?.displayablePath
        }
        val pickStorageLocation = storageLocationPicker(storagePref)
        val openPicker: () -> Unit = {
            try {
                allowAccessStorage(context, storagePref) {
                    pickStorageLocation.launch(null)
                }
            } catch (_: Exception) {
                context.toast(MR.strings.file_picker_error)
            }
        }

        val storageRows = persistentListOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.pref_storage_location),
            ) {
                val friendly = displayPath?.let { friendlyStorageName(it) }
                if (locationValid && friendly != null) {
                    GroupedRow(
                        title = friendly,
                        subtitle = displayPath,
                        chevron = true,
                        onClick = openPicker,
                    )
                } else {
                    GroupedRow(
                        title = stringResource(MR.strings.pref_storage_location),
                        subtitle = stringResource(MR.strings.no_location_set),
                        chevron = true,
                        destructive = true,
                        onClick = openPicker,
                    )
                }
            },
            Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.pref_storage_location_info)),
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.pref_storage_usage),
            ) {
                StorageInfo(
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            },
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_clear_chapter_cache),
                subtitle = stringResource(MR.strings.used_cache, cacheReadableSize),
                onClick = {
                    scope.launchNonCancellable {
                        try {
                            val deletedFiles = chapterCache.clear()
                            withUIContext {
                                context.toast(context.stringResource(MR.strings.cache_deleted, deletedFiles))
                                cacheReadableSizeSema++
                            }
                        } catch (e: Throwable) {
                            logcat(LogPriority.ERROR, e)
                            withUIContext { context.toast(MR.strings.cache_delete_error) }
                        }
                    }
                },
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = libraryPreferences.autoClearChapterCache(),
                title = stringResource(MR.strings.pref_auto_clear_chapter_cache),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = downloadPreferences.downloadCacheRenewInterval(),
                entries = persistentMapOf(
                    -1 to stringResource(KMR.strings.download_cache_renew_interval_manual),
                    1 to stringResource(KMR.strings.download_cache_renew_interval_1hour),
                    2 to stringResource(KMR.strings.download_cache_renew_interval_2hour),
                    6 to stringResource(KMR.strings.download_cache_renew_interval_6hour),
                    12 to stringResource(KMR.strings.download_cache_renew_interval_12hour),
                    24 to stringResource(KMR.strings.download_cache_renew_interval_24hour),
                ),
                title = "Automatic download reindexing",
            ),
            Preference.PreferenceItem.TextPreference(
                title = "Reindex downloads now",
                subtitle = stringResource(MR.strings.pref_invalidate_download_cache_summary),
                onClick = {
                    Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>().invalidateCache()
                    context.toast(MR.strings.download_cache_invalidated)
                },
            ),
        )

        return Preference.PreferenceGroup(title = "Storage", preferenceItems = storageRows)
    }

    private fun friendlyStorageName(path: String): String = when {
        path == "/storage/emulated/0" || path.startsWith("/storage/emulated/0/") -> "Internal storage"
        path.startsWith("/storage/") -> path.trimStart('/').substringBefore('/').replaceFirstChar { it.uppercaseChar() }
        else -> path.substringAfterLast('/').ifEmpty { path }
    }

    @Composable
    fun storageLocationPicker(
        storageDirPref: tachiyomi.core.common.preference.Preference<String>,
    ): ManagedActivityResultLauncher<Uri?, Uri?> {
        val context = LocalContext.current

        return rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            if (uri != null) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION

                // For some reason InkBook devices do not implement the SAF properly. Persistable URI grants do not
                // work. However, simply retrieving the URI and using it works fine for these devices. Access is not
                // revoked after the app is closed or the device is restarted.
                // This also holds for some Samsung devices. Thus, we simply execute inside of a try-catch block and
                // ignore the exception if it is thrown.
                try {
                    context.contentResolver.takePersistableUriPermission(uri, flags)
                } catch (e: SecurityException) {
                    logcat(LogPriority.ERROR, e)
                    context.toast(MR.strings.file_picker_uri_permission_unsupported)
                }

                UniFile.fromUri(context, uri)?.let {
                    storageDirPref.set("") // Trigger recompose
                    storageDirPref.set(it.uri.toString())
                }
            }
        }
    }

    @Composable
    fun storageLocationText(
        storageDirPref: tachiyomi.core.common.preference.Preference<String>,
    ): String {
        val context = LocalContext.current
        val storageDir by storageDirPref.collectAsState()

        var locationValid by remember(storageDir) {
            mutableStateOf(directoryAccessible(context, storageDir))
        }

        LaunchedEffect(storageDir) {
            storageDirPref.changes()
                .collectLatest {
                    locationValid = directoryAccessible(context, storageDir)
                }
        }

        if (!locationValid) {
            return stringResource(MR.strings.no_location_set)
        }

        return remember(storageDir) {
            val file = UniFile.fromUri(context, storageDir.toUri())
            file?.displayablePath
        } ?: stringResource(MR.strings.invalid_location, storageDir)
    }
}
