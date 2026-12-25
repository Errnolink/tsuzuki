package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import mihon.domain.extension.model.isValidExtensionSigningKey
import tachiyomi.data.Database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The backup entry itself is not acceptable; restoring it again gives the same answer. */
class ExtensionStoreRejectedException(message: String) : Exception(message)

class ExtensionStoreRestorer(
    private val database: Database = Injekt.get(),
) {

    suspend operator fun invoke(
        backupStore: BackupExtensionStore,
    ) {
        if (!isValidExtensionSigningKey(backupStore.signingKey)) {
            throw ExtensionStoreRejectedException(
                "Extension store '${backupStore.indexUrl}' has no valid signing key",
            )
        }
        // KMK -->
        val indexUrl = if (backupStore.isLegacy == null) {
            backupStore.indexUrl.removeSuffix("/index.min.json").removeSuffix("/index.json")
                .removeSuffix("/repo.json") + "/repo.json"
        } else {
            backupStore.indexUrl
        }
        // KMK <--
        // One transaction, so an approval between the check and the write is not overwritten.
        database.transaction {
            val existing = database.extension_storeQueries.get(indexUrl).executeAsOneOrNull()
            if (existing != null && existing.approved) {
                if (isValidExtensionSigningKey(existing.signing_key) &&
                    !existing.signing_key.equals(backupStore.signingKey, ignoreCase = true)
                ) {
                    throw ExtensionStoreRejectedException(
                        "Pinned signing key mismatch for approved extension store '$indexUrl'",
                    )
                }
                // Retain existing locally approved store row without downgrading approval or changing pinned key.
                return@transaction
            }
            database.extension_storeQueries.upsert(
                indexUrl = indexUrl,
                name = backupStore.name,
                badgeLabel = backupStore.badgeLabel ?: backupStore.name,
                signingKey = backupStore.signingKey,
                contactWebsite = backupStore.contactWebsite,
                contactDiscord = backupStore.contactDiscord,
                isLegacy = backupStore.isLegacy ?: true,
                extensionListUrl = backupStore.extensionListUrl,
                approved = false,
            )
        }
    }
}
