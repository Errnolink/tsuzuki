package dev.errnolink.tsuzuki.ui.library

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.settings.ConfirmSheet
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import exh.favorites.FavoritesSyncHelper
import exh.favorites.FavoritesSyncStatus
import exh.source.ExhPreferences
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The favorites sync as the Library's menu and the E-Hentai settings start it. */
@Immutable
class FavoritesSync internal constructor(
    val status: FavoritesSyncStatus,
    /** Asks whether to sync, the first time with the notes on what a sync does. */
    val ask: () -> Unit,
)

/** Brings the sheets of the sync along: its questions, how far it is and how it ended. */
@Composable
fun rememberFavoritesSync(): FavoritesSync {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exhPreferences = remember { Injekt.get<ExhPreferences>() }
    val navigator = LocalNavigator.currentOrThrow
    val helper = remember { FavoritesSyncHelper(context) }
    val status by helper.status.collectAsState()
    var showIntroWarning by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }

    if (showIntroWarning) {
        ConfirmSheet(
            visible = true,
            title = stringResource(SYMR.strings.favorites_sync_notes),
            message = remember {
                HtmlCompat.fromHtml(
                    context.stringResource(SYMR.strings.favorites_sync_notes_message),
                    HtmlCompat.FROM_HTML_MODE_LEGACY,
                ).toString()
            },
            confirmLabel = stringResource(MR.strings.action_ok),
            onConfirm = {
                showIntroWarning = false
                exhPreferences.exhShowSyncIntro().set(false)
                showConfirm = true
            },
            onDismissRequest = { showIntroWarning = false },
        )
    }
    if (showConfirm) {
        ConfirmSheet(
            visible = true,
            title = stringResource(SYMR.strings.favorites_sync),
            message = stringResource(SYMR.strings.favorites_sync_conformation_message),
            confirmLabel = stringResource(MR.strings.action_ok),
            onConfirm = {
                showConfirm = false
                helper.runSync(scope)
            },
            onDismissRequest = { showConfirm = false },
        )
    }

    FavoritesSyncSheet(
        status = status,
        onStop = helper::stop,
        setStatusIdle = { helper.status.value = FavoritesSyncStatus.Idle },
        onOpenManga = { navigator.push(MangaScreen(it)) },
    )

    return remember(status) {
        FavoritesSync(status) {
            if (exhPreferences.exhShowSyncIntro().get()) showIntroWarning = true else showConfirm = true
        }
    }
}

@Composable
private fun FavoritesSyncSheet(
    status: FavoritesSyncStatus,
    onStop: () -> Unit,
    setStatusIdle: () -> Unit,
    onOpenManga: (Long) -> Unit,
) {
    when (status) {
        FavoritesSyncStatus.Idle -> Unit

        FavoritesSyncStatus.Initializing,
        is FavoritesSyncStatus.Processing,
        -> DetentSheet(
            visible = true,
            title = stringResource(SYMR.strings.favorites_syncing),
            onDismissRequest = {},
            kind = SheetKind.Confirm,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = TsuzukiTheme.spacing.gutter, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TsuzukiText(
                    text = favoritesSyncStatusText(status).orEmpty(),
                    style = TsuzukiTheme.typography.callout.copy(textAlign = TextAlign.Center),
                    color = TsuzukiTheme.colors.secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Its place stays while the library is written, so the sheet doesn't jump at the end
                PillButton(
                    label = stringResource(SYMR.strings.action_stop),
                    onClick = onStop,
                    prominent = false,
                    enabled = status.canStop,
                    modifier = Modifier.fillMaxWidth(),
                    large = true,
                )
            }
        }

        is FavoritesSyncStatus.BadLibraryState.MangaInMultipleCategories -> ConfirmSheet(
            visible = true,
            title = stringResource(SYMR.strings.favorites_sync_error),
            message = stringResource(
                SYMR.strings.favorites_sync_bad_library_state,
                stringResource(
                    SYMR.strings.favorites_sync_gallery_in_multiple_categories,
                    status.mangaTitle,
                    status.categories.joinToString(),
                ),
            ),
            confirmLabel = stringResource(SYMR.strings.show_gallery),
            onConfirm = {
                onOpenManga(status.mangaId)
                setStatusIdle()
            },
            onDismissRequest = setStatusIdle,
        )

        is FavoritesSyncStatus.CompleteWithErrors -> {
            val context = LocalContext.current
            ConfirmSheet(
                visible = true,
                title = stringResource(SYMR.strings.favorites_sync_done_errors),
                message = status.messages.joinToString(separator = "\n") {
                    favoritesSyncErrorText(context, it)
                },
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = setStatusIdle,
                onDismissRequest = setStatusIdle,
            )
        }

        is FavoritesSyncStatus.SyncError -> {
            val context = LocalContext.current
            ConfirmSheet(
                visible = true,
                title = stringResource(SYMR.strings.favorites_sync_error),
                message = stringResource(
                    SYMR.strings.favorites_sync_error_string,
                    when (status) {
                        is FavoritesSyncStatus.SyncError.GallerySyncError ->
                            favoritesSyncErrorText(context, status)
                        FavoritesSyncStatus.SyncError.NotLoggedInSyncError ->
                            context.stringResource(SYMR.strings.please_login)
                        FavoritesSyncStatus.SyncError.FailedToFetchFavorites ->
                            context.stringResource(SYMR.strings.favorites_sync_failed_to_featch)
                        is FavoritesSyncStatus.SyncError.UnknownSyncError ->
                            context.stringResource(SYMR.strings.favorites_sync_unknown_error, status.message)
                        is FavoritesSyncStatus.SyncError.Banned,
                        is FavoritesSyncStatus.SyncError.AskedToWait,
                        is FavoritesSyncStatus.SyncError.ImageLimit,
                        is FavoritesSyncStatus.SyncError.Refused,
                        is FavoritesSyncStatus.SyncError.Unexpected,
                        -> siteStoppedText(context, status)
                    },
                ),
                confirmLabel = stringResource(MR.strings.action_ok),
                onConfirm = setStatusIdle,
                onDismissRequest = setStatusIdle,
            )
        }
    }
}

@Composable
private fun favoritesSyncStatusText(status: FavoritesSyncStatus): String? {
    val context = LocalContext.current
    return when (status) {
        FavoritesSyncStatus.Idle -> null

        FavoritesSyncStatus.Initializing ->
            context.stringResource(SYMR.strings.favorites_sync_initializing)

        is FavoritesSyncStatus.BadLibraryState.MangaInMultipleCategories ->
            context.stringResource(
                SYMR.strings.favorites_sync_gallery_in_multiple_categories,
                status.mangaTitle,
                status.categories.joinToString(),
            )

        is FavoritesSyncStatus.CompleteWithErrors ->
            context.stringResource(SYMR.strings.favorites_sync_done_errors)

        FavoritesSyncStatus.SyncError.NotLoggedInSyncError ->
            context.stringResource(SYMR.strings.please_login)
        FavoritesSyncStatus.SyncError.FailedToFetchFavorites ->
            context.stringResource(SYMR.strings.favorites_sync_failed_to_featch)
        is FavoritesSyncStatus.SyncError.UnknownSyncError ->
            context.stringResource(SYMR.strings.favorites_sync_unknown_error, status.message)
        is FavoritesSyncStatus.SyncError.Banned,
        is FavoritesSyncStatus.SyncError.AskedToWait,
        is FavoritesSyncStatus.SyncError.ImageLimit,
        is FavoritesSyncStatus.SyncError.Refused,
        is FavoritesSyncStatus.SyncError.Unexpected,
        -> siteStoppedText(context, status)
        is FavoritesSyncStatus.SyncError.GallerySyncError.GalleryAddFail ->
            context.stringResource(SYMR.strings.favorites_sync_failed_to_add_to_local) +
                context.stringResource(
                    SYMR.strings.favorites_sync_failed_to_add_to_local_error,
                    status.title,
                    status.reason,
                )
        is FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail ->
            context.stringResource(SYMR.strings.favorites_sync_failed_to_add_to_local) +
                context.stringResource(
                    SYMR.strings.favorites_sync_failed_to_add_to_local_unknown_type,
                    status.title,
                    status.url,
                )
        is FavoritesSyncStatus.SyncError.GallerySyncError.UnableToAddGalleryToRemote ->
            context.stringResource(SYMR.strings.favorites_sync_unable_to_add_to_remote, status.title, status.gid)
        FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote ->
            context.stringResource(SYMR.strings.favorites_sync_unable_to_delete)

        FavoritesSyncStatus.Processing.VerifyingLibrary ->
            context.stringResource(SYMR.strings.favorites_sync_verifying_library)
        FavoritesSyncStatus.Processing.DownloadingFavorites ->
            context.stringResource(SYMR.strings.favorites_sync_downloading)
        FavoritesSyncStatus.Processing.CalculatingRemoteChanges ->
            context.stringResource(SYMR.strings.favorites_sync_calculating_remote_changes)
        FavoritesSyncStatus.Processing.CalculatingLocalChanges ->
            context.stringResource(SYMR.strings.favorites_sync_calculating_local_changes)
        FavoritesSyncStatus.Processing.SyncingCategoryNames ->
            context.stringResource(SYMR.strings.favorites_sync_syncing_category_names)
        is FavoritesSyncStatus.Processing.RemovingRemoteGalleries ->
            context.stringResource(SYMR.strings.favorites_sync_removing_galleries, status.galleryCount)
        is FavoritesSyncStatus.Processing.AddingGalleryToRemote ->
            if (status.isThrottling) {
                context.stringResource(
                    SYMR.strings.favorites_sync_processing_throttle,
                    context.stringResource(SYMR.strings.favorites_sync_adding_to_remote, status.index, status.total),
                )
            } else {
                context.stringResource(SYMR.strings.favorites_sync_adding_to_remote, status.index, status.total)
            }
        is FavoritesSyncStatus.Processing.RemovingGalleryFromLocal ->
            context.stringResource(SYMR.strings.favorites_sync_remove_from_local, status.index, status.total)
        is FavoritesSyncStatus.Processing.AddingGalleryToLocal ->
            if (status.isThrottling) {
                context.stringResource(
                    SYMR.strings.favorites_sync_processing_throttle,
                    context.stringResource(SYMR.strings.favorites_sync_add_to_local, status.index, status.total),
                )
            } else {
                context.stringResource(SYMR.strings.favorites_sync_add_to_local, status.index, status.total)
            }
        FavoritesSyncStatus.Processing.CleaningUp ->
            context.stringResource(SYMR.strings.favorites_sync_cleaning_up)
    }
}

/** The site ended the sync, so nothing more was sent. */
private fun siteStoppedText(context: Context, error: FavoritesSyncStatus.SyncError): String = when (error) {
    is FavoritesSyncStatus.SyncError.AskedToWait -> error.minutes
        ?.let { context.pluralStringResource(MR.plurals.tsuzuki_eh_sync_wait, it, it) }
        ?: context.stringResource(MR.strings.tsuzuki_eh_sync_too_many)
    is FavoritesSyncStatus.SyncError.Refused ->
        context.stringResource(MR.strings.tsuzuki_eh_sync_refused, error.code)
    is FavoritesSyncStatus.SyncError.Unexpected ->
        context.stringResource(MR.strings.tsuzuki_eh_sync_unexpected, error.text)
    FavoritesSyncStatus.SyncError.ImageLimit -> context.stringResource(MR.strings.tsuzuki_eh_sync_image_limit)
    else -> context.stringResource(MR.strings.tsuzuki_eh_sync_banned)
}

private fun favoritesSyncErrorText(
    context: Context,
    error: FavoritesSyncStatus.SyncError.GallerySyncError,
): String = when (error) {
    is FavoritesSyncStatus.SyncError.GallerySyncError.UnableToAddGalleryToRemote ->
        context.stringResource(SYMR.strings.favorites_sync_unable_to_add_to_remote, error.title, error.gid)
    FavoritesSyncStatus.SyncError.GallerySyncError.UnableToDeleteFromRemote ->
        context.stringResource(SYMR.strings.favorites_sync_unable_to_delete)
    is FavoritesSyncStatus.SyncError.GallerySyncError.GalleryAddFail ->
        context.stringResource(SYMR.strings.favorites_sync_failed_to_add_to_local_error, error.title, error.reason)
    is FavoritesSyncStatus.SyncError.GallerySyncError.InvalidGalleryFail ->
        context.stringResource(SYMR.strings.favorites_sync_failed_to_add_to_local_unknown_type, error.title, error.url)
}
