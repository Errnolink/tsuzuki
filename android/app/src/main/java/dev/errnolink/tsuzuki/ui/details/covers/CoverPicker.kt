package dev.errnolink.tsuzuki.ui.details.covers

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Lets the reader choose one picture, in Android's photo picker where the phone has one and in its file chooser
 * otherwise. Either hands over only that picture, so neither needs a permission.
 *
 * @param onNone called when the phone has nothing to choose a picture with.
 */
@Composable
internal fun rememberCoverPicker(onNone: () -> Unit, onPicture: (Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val picked by rememberUpdatedState(onPicture)
    val photos = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> uri?.let { picked(it) } }
    val files = rememberLauncherForActivityResult(GetContent()) { uri -> uri?.let { picked(it) } }
    return {
        openCoverPicker(
            hasPhotoPicker = { PickVisualMedia.isPhotoPickerAvailable(context) },
            photos = { photos.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
            files = { files.launch("image/*") },
            onNone = onNone,
        )
    }
}

/** The phone is asked each time, since the picker can come with an update while the app runs. */
internal fun openCoverPicker(hasPhotoPicker: () -> Boolean, photos: () -> Unit, files: () -> Unit, onNone: () -> Unit) {
    val ways = if (hasPhotoPicker()) listOf(photos, files) else listOf(files)
    for (open in ways) {
        try {
            return open()
        } catch (_: ActivityNotFoundException) {
            // On to the next.
        }
    }
    onNone()
}
