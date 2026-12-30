package mihon.core.archive

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.concurrent.Volatile
import mihon.core.archive.ArchiveEntry as MihonArchiveEntry

class ArchiveInputStream(
    buffer: Long,
    size: Long,
    // SY -->
    encrypted: Boolean,
    // SY <--
    private val onClose: () -> Unit = {},
) : InputStream() {
    private val lock = java.lang.Object()

    @Volatile
    private var isClosed = false
    private var operationActive = false
    private var freePending = false
    private var closeNotified = false

    private var archive = 0L

    init {
        try {
            archive = Archive.readNew()
            // SY -->
            if (encrypted) {
                Archive.readAddPassphrase(archive, CbzCrypto.getDecryptedPasswordCbz())
            }
            // SY <--
            Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
            Archive.readSupportFilterAll(archive)
            Archive.readSupportFormatAll(archive)
            Archive.readOpenMemoryUnsafe(archive, buffer, size)
        } catch (e: Throwable) {
            if (archive == 0L) {
                synchronized(lock) {
                    isClosed = true
                    closeNotified = true
                }
                onClose()
            } else {
                close()
            }
            throw e
        }
    }

    private val oneByteBuffer = ByteBuffer.allocateDirect(1)

    override fun read(): Int {
        oneByteBuffer.clear()
        return if (read(oneByteBuffer) == -1) -1 else oneByteBuffer.get(0).toUByte().toInt()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = read(ByteBuffer.wrap(b, off, len))

    private fun read(buffer: ByteBuffer): Int = withOperation {
        readInto(buffer) { Archive.readData(archive, it) }
    }

    private inline fun <T> withOperation(block: () -> T): T {
        synchronized(lock) {
            checkOpen()
            while (operationActive) {
                try {
                    lock.wait()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Archive stream operation interrupted", e)
                }
                checkOpen()
            }
            operationActive = true
        }
        try {
            return block()
        } finally {
            finishOperation()
        }
    }

    private fun finishOperation() {
        val free = synchronized(lock) {
            operationActive = false
            lock.notifyAll()
            if (freePending) {
                freePending = false
                true
            } else {
                false
            }
        }
        if (free) finishClose()
    }

    private fun checkOpen() {
        if (isClosed) throw ArchiveInputStreamClosedException()
    }

    override fun close() {
        val free = synchronized(lock) {
            if (isClosed) return
            isClosed = true
            if (operationActive) {
                freePending = true
                false
            } else {
                true
            }
        }
        if (free) finishClose()
    }

    private fun finishClose() {
        synchronized(lock) {
            if (closeNotified) return
            closeNotified = true
        }
        if (archive != 0L) Archive.readFree(archive)
        onClose()
    }

    fun getNextEntry(): MihonArchiveEntry? = withOperation {
        Archive.readNextHeader(archive).takeUnless { it == 0L }?.let { entry ->
            val name = ArchiveEntry.pathnameUtf8(entry) ?: ArchiveEntry.pathname(entry)?.decodeToString() ?: return@let null
            val isFile = ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFREG
            // SY -->
            val isEncrypted = ArchiveEntry.isEncrypted(entry)
            // SY <--
            MihonArchiveEntry(
                name,
                isFile,
                // SY -->
                isEncrypted,
                // SY <--
            )
        }
    }
}
class ArchiveInputStreamClosedException : IOException("Archive stream is closed")

/**
 * Fills only the room between the position and the limit of [buffer], and returns how much that was, or -1 at the end.
 * The picture decoders of Android copy as many bytes as a stream says it read, so one byte more than asked for
 * lands in memory that is not theirs.
 */
fun readInto(buffer: ByteBuffer, fill: (ByteBuffer) -> Unit): Int {
    if (!buffer.hasRemaining()) return 0
    val start = buffer.position()
    fill(buffer)
    return (buffer.position() - start).takeIf { it > 0 } ?: -1
}
