package tachiyomi.core.common.storage

import android.content.Context
import android.os.FileUtils
import com.hippo.unifile.UniFile
import java.io.File

class UniFileTempFileManager(
    private val context: Context,
) {

    private val dir = File(context.externalCacheDir, "tmp")

    fun createTempFile(file: UniFile): File {
        dir.mkdirs()

        val inputStream = context.contentResolver.openInputStream(file.uri)!!
        val tempFile = File.createTempFile(
            file.nameWithoutExtension.orEmpty().padEnd(3), // Prefix must be 3+ chars
            null,
            dir,
        )

        FileUtils.copy(inputStream, tempFile.outputStream())

        return tempFile
    }

    fun deleteTempFiles() {
        dir.deleteRecursively()
    }
}
