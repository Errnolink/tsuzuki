package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import dev.errnolink.tsuzuki.sync.SyncRefused
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import exh.log.xLogE
import exh.log.xLogI
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.CacheControl
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.HashingSink
import okio.blackholeSink
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class WebDavSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,
    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(context, json, syncPreferences) {

    private class WebDavException(message: String?) : Exception(message)

    private val url: String = syncPreferences.webDavUrl().get().trim()
    private val folder: String = syncPreferences.webDavFolder().get().trim('/')
    private val username: String = syncPreferences.webDavUsername().get().trim()
    private val password: String = syncPreferences.webDavPassword().get()
    private val credentials: String = Credentials.basic(username, password)

    private fun buildWebDavFileUrl(fileName: String = "backup.proto"): String {
        val cleanBase = url.trimEnd('/')
        return if (folder.isNotEmpty()) "$cleanBase/$folder/$fileName" else "$cleanBase/$fileName"
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .build()
    }

    private fun validateSettings() {
        if (url.toHttpUrlOrNull() == null) throw WebDavException("Invalid WebDAV address.")
        if (username.isBlank() || password.isBlank()) {
            throw WebDavException("Username or password cannot be empty.")
        }
    }

    private suspend fun ensureFolderExists() {
        if (folder.isEmpty()) return
        val baseUrl = url.trimEnd('/')
        val folderParts = folder.split('/').filter { it.isNotEmpty() }
        if (folderParts.isEmpty()) return

        var currentPath = baseUrl
        for (part in folderParts) {
            currentPath = "$currentPath/$part"
            if (!createSingleFolder(currentPath)) {
                throw WebDavException("Failed to create folder: $currentPath")
            }
        }
    }

    private suspend fun createSingleFolder(folderUrl: String): Boolean {
        val request = Request.Builder()
            .url("$folderUrl/")
            .method("MKCOL", null)
            .header("Authorization", credentials)
            .header("Content-Length", "0")
            .build()

        val response = client.newCall(request).await()
        if (response.code == HttpStatus.SC_UNAUTHORIZED) {
            response.close()
            throw SyncRefused("WebDAV sign-in failed (401)")
        }
        val success = response.isSuccessful || response.code == 405 || response.code == 409
        response.close()
        return success
    }

    override suspend fun doSync(syncData: SyncData): SyncResult {
        try {
            validateSettings()
            ensureFolderExists()
            val remote = pullSyncData()
            val merged = if (remote.data != null) mergeFile(syncData, remote.data) else toFile(syncData)
            val backup = requireNotNull(merged.backup)
            val written = pushSyncData(backup, remote)
            return SyncResult(fromFile(backup), changed = remote.data != null, webDavEtag = written)
        } catch (e: Exception) {
            xLogE("WebDAV sync error:", e)
            notifier.showSyncError(e.message)
            throw e
        }
    }

    /** A new file has neither validator. Only a previously applied strong tag can stand in for the body. */
    private class Remote(val data: SyncData? = null, val tag: String? = null, val digest: ByteArray? = null)

    private fun strongTag(value: String?) = value?.takeIf {
        it.length >= 2 && it.first() == '"' && it.indexOf('"', 1) == it.lastIndex
    }

    private suspend fun download(tag: String? = null): okhttp3.Response {
        val headers = Headers.Builder().add("Authorization", credentials)
        if (tag != null) headers.add("If-None-Match", tag)
        val request = GET(buildWebDavFileUrl(), headers.build(), CacheControl.FORCE_NETWORK)
        return client.newCall(request).await()
    }

    private suspend fun pullSyncData(): Remote {
        val lastTag = strongTag(syncPreferences.lastSyncEtag().get())
        return download(lastTag).use { response ->
            when (response.code) {
                HttpStatus.SC_NOT_MODIFIED -> Remote(tag = checkNotNull(lastTag))
                HttpStatus.SC_NOT_FOUND -> Remote()
                HttpStatus.SC_UNAUTHORIZED -> throw SyncRefused("WebDAV sign-in failed (401)")
                HttpStatus.SC_OK -> {
                    val tag = strongTag(response.header("ETag"))
                    val bytes = response.body.bytes()
                    if (bytes.isEmpty()) throw WebDavException("The WebDAV backup is empty.")
                    val backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                    val digest = if (tag == null) MessageDigest.getInstance("SHA-256").digest(bytes) else null
                    Remote(SyncData(backup = backup), tag, digest)
                }
                else -> throw WebDavException("Failed to download: HTTP ${response.code}")
            }
        }
    }

    // Weak tags cannot guard a write. Re-read without caching immediately before PUT and compare
    // the entire body without decoding or retaining a second library. If-Match: * still prevents
    // recreating a deleted file, but only a strong server tag closes the race after this read.
    private suspend fun recheck(digest: ByteArray): String = download().use { response ->
        if (response.code == HttpStatus.SC_UNAUTHORIZED) throw SyncRefused("WebDAV sign-in failed (401)")
        if (response.code != HttpStatus.SC_OK) throw WebDavException("Failed to recheck the WebDAV backup: HTTP ${response.code}")
        val sink = HashingSink.sha256(blackholeSink())
        response.body.source().readAll(sink)
        if (!digest.contentEquals(sink.hash.toByteArray())) throw WebDavException("Another device changed the WebDAV backup. Sync again.")
        strongTag(response.header("ETag")) ?: "*"
    }

    private suspend fun pushSyncData(backup: Backup, remote: Remote): String {

        val byteArray = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        if (byteArray.isEmpty()) throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))

        val body = byteArray.toRequestBody("application/octet-stream".toMediaType())
        val headersBuilder = Headers.Builder().add("Authorization", credentials)
        when {
            remote.tag != null -> headersBuilder.add("If-Match", remote.tag)
            remote.digest != null -> headersBuilder.add("If-Match", recheck(remote.digest))
            else -> headersBuilder.add("If-None-Match", "*")
        }

        val requestUrl = buildWebDavFileUrl()
        val request = PUT(requestUrl, headers = headersBuilder.build(), body = body)
        return client.newCall(request).await().use { response ->
            when {
                response.isSuccessful -> {
                    lastSynced.rememberTitles(backup.backupManga)
                    xLogI("WebDAV sync completed")
                    strongTag(response.header("ETag")).orEmpty()
                }
                response.code == HttpStatus.SC_PRECONDITION_FAILED -> {
                    throw WebDavException("Another device changed the WebDAV backup. Sync again.")
                }
                else -> throw WebDavException("Upload failed: HTTP ${response.code}")
            }
        }
    }
}
