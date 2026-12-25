package mihon.domain.extension.interactor

import mihon.domain.extension.repository.ExtensionStoreRepository

class ApproveExtensionStore(
    private val repository: ExtensionStoreRepository,
) {
    suspend operator fun invoke(indexUrl: String, signingKey: String): Result<Unit> {
        return repository.approve(indexUrl, signingKey)
    }
}
