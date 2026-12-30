package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    val size = pfd.statSize
    val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    private val lock = Any()
    private var closed = false
    private var openStreams = 0
    private var mappingReleased = false

    // SY -->
    var encrypted: Boolean = false
        private set
    var wrongPassword: Boolean? = null
        private set
    val archiveHashCode = pfd.hashCode()

    init {
        try {
            checkEncryptionStatus()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }
    // SY <--

    inline fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = openStream().use {
        block(generateSequence { it.getNextEntry() })
    }

    fun getInputStream(entryName: String): InputStream? {
        val archive = openStream()
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return archive
                }
            }
        } catch (e: Throwable) {
            archive.close()
            throw e
        }
        archive.close()
        return null
    }

    // SY -->
    private fun checkEncryptionStatus() {
        val archive = openStream()
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.isEncrypted) {
                    encrypted = true
                    isPasswordIncorrect(entry.name)
                    break
                }
            }
        } catch (e: Throwable) {
            archive.close()
            throw e
        }
        archive.close()
    }

    private fun isPasswordIncorrect(entryName: String) {
        try {
            getInputStream(entryName).use { stream ->
                stream!!.read()
            }
        } catch (e: ArchiveException) {
            if (e.message == "Incorrect passphrase") {
                wrongPassword = true
                return
            }
            throw e
        }
        wrongPassword = false
    }
    // SY <--

    @PublishedApi
    internal fun openStream(): ArchiveInputStream {
        synchronized(lock) {
            if (closed) throw IOException("Archive reader is closed")
            openStreams++
        }
        return ArchiveInputStream(
            address,
            size,
            // SY -->
            encrypted,
            // SY <--
            onClose = ::streamClosed,
        )
    }

    private fun streamClosed() {
        val unmap = synchronized(lock) {
            check(openStreams > 0)
            openStreams--
            closed && openStreams == 0 && !mappingReleased
        }
        if (unmap) releaseMapping()
    }

    override fun close() {
        val unmap = synchronized(lock) {
            if (closed) return
            closed = true
            openStreams == 0 && !mappingReleased
        }
        if (unmap) releaseMapping()
    }

    private fun releaseMapping() {
        synchronized(lock) {
            if (mappingReleased) return
            mappingReleased = true
        }
        Os.munmap(address, size)
    }
}
