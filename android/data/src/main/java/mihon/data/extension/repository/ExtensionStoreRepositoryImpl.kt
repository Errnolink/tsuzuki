package mihon.data.extension.repository

import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.NO_SIGNING_KEY
import mihon.domain.extension.model.isValidExtensionSigningKey
import mihon.domain.extension.repository.ExtensionStoreKeyChangedException
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler

class ExtensionStoreRepositoryImpl(
    private val service: ExtensionStoreService,
    private val handler: DatabaseHandler,
) : ExtensionStoreRepository {
    override suspend fun insert(indexUrl: String): Result<Unit> {
        return service.fetch(indexUrl).mapCatching { fetched ->
            if (!fetched.hasValidSigningKey) {
                throw IllegalStateException("Extension store '${fetched.indexUrl}' has no valid signing key")
            }
            handler.await(inTransaction = true) {
                val existingAtRequested = extension_storeQueries.get(indexUrl).executeAsOneOrNull()
                val existingAtResolved = if (fetched.indexUrl != indexUrl) {
                    extension_storeQueries.get(fetched.indexUrl).executeAsOneOrNull()
                } else {
                    null
                }
                listOfNotNull(existingAtRequested, existingAtResolved).forEach { existing ->
                    if (existing.approved &&
                        isValidExtensionSigningKey(existing.signing_key) &&
                        !existing.signing_key.equals(fetched.signingKey, ignoreCase = true)
                    ) {
                        throw IllegalStateException(
                            "Pinned signing key mismatch for extension store '${existing.index_url}'",
                        )
                    }
                }
                extension_storeQueries.upsert(
                    indexUrl = fetched.indexUrl,
                    name = fetched.name,
                    badgeLabel = fetched.badgeLabel,
                    signingKey = fetched.signingKey,
                    contactWebsite = fetched.contact.website,
                    contactDiscord = fetched.contact.discord,
                    isLegacy = fetched.isLegacy,
                    extensionListUrl = fetched.extensionListUrl,
                    approved = true,
                )
            }
        }
    }

    override suspend fun insertFromPreference(indexUrl: String, name: String) {
        handler.await(inTransaction = true) {
            if (extension_storeQueries.get(indexUrl).executeAsOneOrNull() != null) {
                return@await
            }
            extension_storeQueries.upsert(
                indexUrl = indexUrl,
                name = name,
                badgeLabel = name,
                signingKey = NO_SIGNING_KEY,
                contactWebsite = indexUrl,
                contactDiscord = null,
                isLegacy = false,
                extensionListUrl = null,
                approved = false,
            )
        }
    }

    override suspend fun refreshAll(): Map<String, String> {
        val moved = mutableMapOf<String, String>()
        try {
            handler.awaitList {
                extension_storeQueries.getAll()
            }.forEach { store ->
                if (!isValidExtensionSigningKey(store.signing_key)) {
                    fetchMissingKey(store.index_url)
                        .onSuccess { newUrl -> if (newUrl != null) moved[store.index_url] = newUrl }
                        .onFailure {
                            logcat(LogPriority.WARN, it) {
                                "No signing key yet for extension store '${store.name} (${store.index_url})'"
                            }
                        }
                    return@forEach
                }
                if (!store.approved) {
                    return@forEach
                }
                service.fetch(store.index_url)
                    .mapCatching { updated ->
                        if (!updated.hasValidSigningKey ||
                            !updated.signingKey.equals(store.signing_key, ignoreCase = true)
                        ) {
                            throw IllegalStateException(
                                "Pinned signing key mismatch for extension store '${store.index_url}'",
                            )
                        }
                        val written = handler.await(inTransaction = true) {
                            // Removed, or replaced by another store, while it was being fetched: a refresh
                            // must not bring back a store the user took away.
                            val current = extension_storeQueries.get(store.index_url).executeAsOneOrNull()
                            if (current == null || !current.approved || current.signing_key != store.signing_key) {
                                return@await false
                            }
                            if (store.index_url != updated.indexUrl) {
                                val targetExisting = extension_storeQueries.get(updated.indexUrl).executeAsOneOrNull()
                                if (targetExisting != null &&
                                    targetExisting.approved &&
                                    isValidExtensionSigningKey(targetExisting.signing_key) &&
                                    !targetExisting.signing_key.equals(updated.signingKey, ignoreCase = true)
                                ) {
                                    throw IllegalStateException(
                                        "Pinned signing key mismatch for redirected extension store '${updated.indexUrl}'",
                                    )
                                }
                            }
                            extension_storeQueries.upsert(
                                indexUrl = updated.indexUrl,
                                name = updated.name,
                                badgeLabel = updated.badgeLabel,
                                signingKey = store.signing_key,
                                contactWebsite = updated.contact.website,
                                contactDiscord = updated.contact.discord,
                                isLegacy = updated.isLegacy,
                                extensionListUrl = updated.extensionListUrl,
                                approved = true,
                            )
                            if (store.index_url != updated.indexUrl) {
                                extension_storeQueries.delete(store.index_url)
                            }
                            true
                        }
                        if (written && store.index_url != updated.indexUrl) moved[store.index_url] = updated.indexUrl
                    }
                    .onFailure {
                        logcat(LogPriority.ERROR, it) {
                            "Failed to refresh extension store '${store.name} (${store.index_url})'"
                        }
                    }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
        return moved
    }

    /**
     * Fills in the key of a store that has none. It stays pending: the user has not seen this key.
     *
     * @return the new index URL if the store moved.
     */
    private suspend fun fetchMissingKey(indexUrl: String): Result<String?> {
        return service.fetch(indexUrl).mapCatching { fetched ->
            if (!fetched.hasValidSigningKey) {
                throw IllegalStateException("Extension store '${fetched.indexUrl}' has no valid signing key")
            }
            handler.await(inTransaction = true) {
                val existing = extension_storeQueries.get(indexUrl).executeAsOneOrNull()
                if (existing == null || isValidExtensionSigningKey(existing.signing_key)) return@await null
                if (fetched.indexUrl != indexUrl) {
                    extension_storeQueries.delete(indexUrl)
                    val target = extension_storeQueries.get(fetched.indexUrl).executeAsOneOrNull()
                    if (target != null && isValidExtensionSigningKey(target.signing_key)) return@await null
                }
                extension_storeQueries.upsert(
                    indexUrl = fetched.indexUrl,
                    name = fetched.name,
                    badgeLabel = fetched.badgeLabel,
                    signingKey = fetched.signingKey,
                    contactWebsite = fetched.contact.website,
                    contactDiscord = fetched.contact.discord,
                    isLegacy = fetched.isLegacy,
                    extensionListUrl = fetched.extensionListUrl,
                    approved = false,
                )
                fetched.indexUrl.takeIf { it != indexUrl }
            }
        }
    }

    override suspend fun fetchExtensions(
        // KMK -->
        disabledRepos: Set<String>,
        onNoAnswer: (Throwable) -> Unit,
        // KMK <--
    ): List<Extension.Available> {
        return try {
            supervisorScope {
                handler.awaitList {
                    extension_storeQueries.getAll(::extensionStoreMapper)
                }
                    .filter { it.isTrustedForExtensions }
                    // KMK -->
                    .filterNot { it.indexUrl in disabledRepos }
                    // KMK <--
                    .map { store ->
                        async {
                            service.getExtensions(store).onFailure {
                                this@ExtensionStoreRepositoryImpl.logcat(LogPriority.ERROR, it) {
                                    "Failed to fetch extensions for store '${store.name} (${store.indexUrl})'"
                                }
                            }
                        }
                    }
                    .awaitAll()
                    // KMK -->
                    .also { answers -> if (answers.all { it.isFailure }) answers.firstOrNull()?.exceptionOrNull()?.let(onNoAnswer) }
                    // KMK <--
                    .flatMap { it.getOrDefault(emptyList()) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    override suspend fun getAll(): List<ExtensionStore> {
        return handler.awaitList { extension_storeQueries.getAll(::extensionStoreMapper) }
    }

    override fun getAllAsFlow(): Flow<List<ExtensionStore>> {
        return handler.subscribeToList { extension_storeQueries.getAll(::extensionStoreMapper) }
    }

    override fun getCountAsFlow(): Flow<Long> {
        return handler.subscribeToOne {
            extension_storeQueries
                .getCount()
        }
    }

    override suspend fun approve(indexUrl: String, signingKey: String): Result<Unit> {
        return runCatching {
            if (!isValidExtensionSigningKey(signingKey)) {
                throw IllegalStateException("Extension store '$indexUrl' has no valid signing key")
            }
            handler.await(inTransaction = true) {
                extension_storeQueries.approve(indexUrl, signingKey)
                val current = extension_storeQueries.get(indexUrl, ::extensionStoreMapper).executeAsOneOrNull()
                    ?: throw IllegalStateException("Extension store '$indexUrl' not found")
                if (current.signingKey != signingKey) throw ExtensionStoreKeyChangedException(current)
            }
        }
    }

    override suspend fun remove(indexUrl: String) {
        handler.await { extension_storeQueries.delete(indexUrl) }
    }

    private fun extensionStoreMapper(
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        contactWebsite: String,
        contactDiscord: String?,
        isLegacy: Boolean,
        extensionListUrl: String?,
        approved: Boolean,
    ): ExtensionStore = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(
            website = contactWebsite,
            discord = contactDiscord,
        ),
        isLegacy = isLegacy,
        extensionListUrl = extensionListUrl,
        isApproved = approved,
    )
}
