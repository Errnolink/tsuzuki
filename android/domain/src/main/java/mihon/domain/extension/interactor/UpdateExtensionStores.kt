package mihon.domain.extension.interactor

import mihon.domain.extension.repository.ExtensionStoreRepository

class UpdateExtensionStores(
    private val repository: ExtensionStoreRepository,
) {
    /** @return the stores that moved, old index URL to new index URL. */
    suspend operator fun invoke(): Map<String, String> {
        return repository.refreshAll()
    }
}
