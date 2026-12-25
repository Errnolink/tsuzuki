package eu.kanade.domain.extension.interactor

import android.content.pm.PackageInfo
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.KOMIKKU_SIGNATURE
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.preference.getAndSet

class TrustExtension(
    private val repository: ExtensionStoreRepository,
    private val preferences: SourcePreferences,
) {

    fun isTrusted(pkgInfo: PackageInfo, fingerprints: List<String>, stores: List<ExtensionStore>): Boolean {
        // KMK -->
        if (isDebugBuildType) return true
        // KMK <--
        return isTrustedStrict(pkgInfo, fingerprints, stores)
    }

    internal fun isTrustedStrict(
        pkgInfo: PackageInfo,
        fingerprints: List<String>,
        stores: List<ExtensionStore>,
    ): Boolean {
        if (fingerprints.isEmpty()) return false
        if (fingerprints.any { it.equals(KOMIKKU_SIGNATURE, ignoreCase = true) }) return true
        val trustedFingerprints = stores
            .asSequence()
            .filter { it.isTrustedForExtensions }
            .mapTo(HashSet()) { it.signingKey.lowercase() }
        val key = "${pkgInfo.packageName}:${PackageInfoCompat.getLongVersionCode(pkgInfo)}:${fingerprints.last()}"
        return fingerprints.any { it.lowercase() in trustedFingerprints } || key in preferences.trustedExtensions().get()
    }

    fun trust(pkgName: String, versionCode: Long, signatureHash: String) {
        preferences.trustedExtensions().getAndSet { exts ->
            // Remove previously trusted versions
            val removed = exts.filterNot { it.startsWith("$pkgName:") }.toMutableSet()

            removed.also { it += "$pkgName:$versionCode:$signatureHash" }
        }
    }

    fun revokeAll() {
        preferences.trustedExtensions().delete()
    }
}
