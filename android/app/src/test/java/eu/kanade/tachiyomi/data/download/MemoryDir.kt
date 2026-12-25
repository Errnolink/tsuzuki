package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/** A folder without folders in it, whose own rename can fail. */
class MemoryDir {
    val files = ConcurrentHashMap<String, ByteArrayOutputStream>()
    var name = ""
    @Volatile var canRename = true

    /** Runs while the folder gets its name. */
    @Volatile var onRename: () -> Unit = {}

    val file: UniFile = mockk(relaxed = true) {
        every { exists() } returns true
        every { listFiles() } answers { files.keys.sorted().map(::child).toTypedArray() }
        every { findFile(any<String>()) } answers { firstArg<String>().takeIf(files::containsKey)?.let(::child) }
        every { createFile(any<String>()) } answers {
            files[firstArg()] = ByteArrayOutputStream()
            child(firstArg())
        }
        every { renameTo(any()) } answers {
            onRename()
            if (canRename) this@MemoryDir.name = firstArg()
            canRename
        }
    }

    private fun child(first: String): UniFile = mockk(relaxed = true) {
        var current = first
        every { name } answers { current }
        every { isFile } returns true
        every { delete() } answers { files.remove(current) != null }
        every { openOutputStream() } answers { files.getValue(current) }
        every { renameTo(any()) } answers {
            files[firstArg()] = files.remove(current)!!
            current = firstArg()
            true
        }
    }
}
