package mihon.domain.extension.repository

import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.flow.Flow
import mihon.domain.extension.model.ExtensionStore

class ExtensionStoreKeyChangedException(val current: ExtensionStore) :
    IllegalStateException("Signing key of extension store '${current.indexUrl}' changed before it was approved")

class ExtensionIndexFailure(val store: ExtensionStore, cause: Throwable) : Exception(cause)
interface ExtensionStoreRepository {
    suspend fun insert(indexUrl: String): Result<Unit>

    suspend fun insertFromPreference(indexUrl: String, name: String)

    /** @return the stores that moved, old index URL to new index URL. */
    suspend fun refreshAll(): Map<String, String>

    suspend fun fetchExtensions(
        // KMK -->
        disabledRepos: Set<String>,
        /** One [ExtensionIndexFailure] for each trusted, enabled store that could not answer. */
        onFailure: (Throwable) -> Unit = {},
        // KMK <--
    ): List<Extension.Available>

    suspend fun getAll(): List<ExtensionStore>

    fun getAllAsFlow(): Flow<List<ExtensionStore>>

    fun getCountAsFlow(): Flow<Long>

    /**
     * Approves the store only while it still has [signingKey], the key the user was shown.
     * Fails with [ExtensionStoreKeyChangedException] when the store has another key by now.
     */
    suspend fun approve(indexUrl: String, signingKey: String): Result<Unit>

    suspend fun remove(indexUrl: String)
}
