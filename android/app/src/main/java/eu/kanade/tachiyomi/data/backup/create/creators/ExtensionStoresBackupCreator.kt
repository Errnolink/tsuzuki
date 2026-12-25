package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.backupExtensionStoreMapper
import mihon.domain.extension.interactor.GetExtensionStores
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ExtensionStoresBackupCreator(
    private val getExtensionStores: GetExtensionStores = Injekt.get(),
) {

    /**
     * A store that waits for approval is part of a backup: a restored store always waits, so nothing is
     * trusted by carrying it along. A store without a key is not, because a restore refuses it.
     *
     * @param approvedOnly for a sync, which hands on only what the user approved here.
     */
    suspend operator fun invoke(approvedOnly: Boolean = false): List<BackupExtensionStore> {
        return getExtensionStores.get()
            .filter { if (approvedOnly) it.isTrustedForExtensions else it.hasValidSigningKey }
            .map(backupExtensionStoreMapper)
    }
}
