package dev.errnolink.tsuzuki.extension

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.util.lang.Hash
import logcat.LogPriority
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.KOMIKKU_SIGNATURE
import mihon.domain.extension.model.isValidExtensionSigningKey
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * Fail-closed platform APK verifier executed before any extension installation
 * (LEGACY, PRIVATE, PACKAGEINSTALLER, SHIZUKU, and synced private installs).
 *
 * Verifies the actual staged APK archive via [PackageManager.getPackageArchiveInfo]
 * against:
 *  1. Expected extension package name and required `tachiyomi.extension` feature.
 *  2. Approved extension store pinned signing key.
 *  3. Any currently installed copy (both shared and private) signing identity
 *     (and non-downgrade version check when requested for private installs).
 */
internal object ExtensionApkVerifier {

    const val EXTENSION_FEATURE = "tachiyomi.extension"
    const val PRIVATE_EXTENSION_EXTENSION = "ext"

    // A store supplies both the package and signing-key parts of the cache name. The manual
    // list also appends a numeric source ID to a package when one APK offers several sources.
    private val packageName = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+""")
    private val cacheKey = Regex("""[A-Za-z0-9_.-]+""")

    fun canStage(pkg: String, key: String): Boolean = packageName.matches(pkg) && cacheKey.matches(key)

    @Suppress("DEPRECATION")
    val PACKAGE_FLAGS: Int = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    sealed interface VerificationResult {
        data class Valid(
            val archiveInfo: PackageInfo,
            val apkSigners: List<String>,
            val hasExistingInstall: Boolean,
        ) : VerificationResult

        data class Rejected(
            val reason: RejectionReason,
            val message: String,
        ) : VerificationResult
    }

    enum class RejectionReason {
        MISSING_OR_UNREADABLE_APK,
        INVALID_EXPECTED_METADATA,
        UNAPPROVED_STORE,
        STORE_KEY_MISMATCH,
        UNPARSEABLE_APK,
        NOT_AN_EXTENSION,
        PACKAGE_NAME_MISMATCH,
        UNSIGNED_APK,
        APK_SIGNER_MISMATCH,
        INSTALLED_UNVERIFIABLE,
        INSTALLED_SIGNER_MISMATCH,
        DOWNGRADE_NOT_ALLOWED,
    }

    fun verify(
        context: Context,
        apkFile: File,
        extension: Extension,
        approvedStores: List<ExtensionStore>,
        enforceNonDowngrade: Boolean,
    ): VerificationResult {
        val availableStore = (extension as? Extension.Available)?.store
        return verify(
            context = context,
            apkFile = apkFile,
            expectedPkgName = extension.pkgName,
            expectedSigningKey = availableStore?.signingKey ?: extension.signatureHash,
            expectedStoreIndexUrl = availableStore?.indexUrl,
            approvedStores = approvedStores,
            enforceNonDowngrade = enforceNonDowngrade,
        )
    }

    fun verify(
        context: Context,
        apkFile: File,
        expectedPkgName: String,
        expectedSigningKey: String,
        expectedStoreIndexUrl: String?,
        approvedStores: List<ExtensionStore>,
        enforceNonDowngrade: Boolean,
    ): VerificationResult {
        if (!packageName.matches(expectedPkgName) || !isValidExtensionSigningKey(expectedSigningKey)) {
            return VerificationResult.Rejected(
                RejectionReason.INVALID_EXPECTED_METADATA,
                "Missing expected package name or valid signing key",
            )
        }

        val approvedKey = resolveApprovedSigningKey(
            expectedSigningKey = expectedSigningKey,
            expectedStoreIndexUrl = expectedStoreIndexUrl,
            approvedStores = approvedStores,
        ) ?: return VerificationResult.Rejected(
            if (expectedStoreIndexUrl != null &&
                approvedStores.any { it.indexUrl.equals(expectedStoreIndexUrl, ignoreCase = true) && it.isTrustedForExtensions }
            ) {
                RejectionReason.STORE_KEY_MISMATCH
            } else {
                RejectionReason.UNAPPROVED_STORE
            },
            "Source store '$expectedStoreIndexUrl' is not approved or does not match expected signing key",
        )

        if (!apkFile.isFile || !apkFile.canRead()) {
            return VerificationResult.Rejected(
                RejectionReason.MISSING_OR_UNREADABLE_APK,
                "APK file '${apkFile.absolutePath}' does not exist or is unreadable",
            )
        }

        val pm = context.packageManager
        val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, PACKAGE_FLAGS)
            ?: return VerificationResult.Rejected(
                RejectionReason.UNPARSEABLE_APK,
                "Failed to parse APK archive '${apkFile.name}'",
            )

        if (!isPackageAnExtension(archiveInfo)) {
            return VerificationResult.Rejected(
                RejectionReason.NOT_AN_EXTENSION,
                "APK '${apkFile.name}' does not declare required '$EXTENSION_FEATURE' feature",
            )
        }

        if (archiveInfo.packageName != expectedPkgName) {
            return VerificationResult.Rejected(
                RejectionReason.PACKAGE_NAME_MISMATCH,
                "APK package '${archiveInfo.packageName}' does not match expected '$expectedPkgName'",
            )
        }

        val apkSigners = extractSignatureHashes(archiveInfo)
        if (apkSigners.isNullOrEmpty()) {
            return VerificationResult.Rejected(
                RejectionReason.UNSIGNED_APK,
                "APK for '$expectedPkgName' has no verifiable signing certificates",
            )
        }

        val apkHasMultiple = hasMultipleSigners(archiveInfo)
        val matchesApprovedKey = if (apkHasMultiple) {
            apkSigners.all { it.equals(approvedKey, ignoreCase = true) }
        } else {
            apkSigners.last().equals(approvedKey, ignoreCase = true)
        }
        if (!matchesApprovedKey) {
            return VerificationResult.Rejected(
                RejectionReason.APK_SIGNER_MISMATCH,
                "APK signing identity for '$expectedPkgName' does not match approved store key",
            )
        }

        val installedPackages = mutableListOf<PackageInfo>()

        val privateFile = File(File(context.filesDir, "exts"), "$expectedPkgName.$PRIVATE_EXTENSION_EXTENSION")
        if (privateFile.exists()) {
            if (!privateFile.isFile || !privateFile.canRead()) {
                return VerificationResult.Rejected(
                    RejectionReason.INSTALLED_UNVERIFIABLE,
                    "Existing private extension file for '$expectedPkgName' cannot be read",
                )
            }
            // A file with no readable package or signer never loads and has no identity to protect.
            // The new APK already matches the approved store key, so it may replace the file.
            val privatePkg = pm.getPackageArchiveInfo(privateFile.absolutePath, PACKAGE_FLAGS)
            if (privatePkg != null && !extractSignatureHashes(privatePkg).isNullOrEmpty()) {
                installedPackages.add(privatePkg)
            } else {
                logcat(LogPriority.WARN) { "Private extension file for '$expectedPkgName' is corrupt and can be replaced" }
            }
        }

        val sharedPkg = try {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(expectedPkgName, PACKAGE_FLAGS)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        if (sharedPkg != null) {
            installedPackages.add(sharedPkg)
        }

        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        for (installedPkg in installedPackages) {
            val installedSigners = extractSignatureHashes(installedPkg)
            if (installedSigners.isNullOrEmpty()) {
                return VerificationResult.Rejected(
                    RejectionReason.INSTALLED_UNVERIFIABLE,
                    "Existing installation of '$expectedPkgName' has no verifiable signing certificates",
                )
            }

            val installedHasMultiple = hasMultipleSigners(installedPkg)
            val signerMatchesInstalled = if (apkHasMultiple || installedHasMultiple) {
                apkSigners.map { it.lowercase() }.toSet() == installedSigners.map { it.lowercase() }.toSet()
            } else {
                apkSigners.last().equals(installedSigners.last(), ignoreCase = true)
            }
            if (!signerMatchesInstalled) {
                return VerificationResult.Rejected(
                    RejectionReason.INSTALLED_SIGNER_MISMATCH,
                    "APK signing identity for '$expectedPkgName' does not match currently installed signer",
                )
            }

            if (enforceNonDowngrade && archiveVersionCode < PackageInfoCompat.getLongVersionCode(installedPkg)) {
                return VerificationResult.Rejected(
                    RejectionReason.DOWNGRADE_NOT_ALLOWED,
                    "APK version $archiveVersionCode is lower than installed version ${PackageInfoCompat.getLongVersionCode(installedPkg)}",
                )
            }
        }

        return VerificationResult.Valid(
            archiveInfo = archiveInfo,
            apkSigners = apkSigners,
            hasExistingInstall = installedPackages.isNotEmpty(),
        )
    }

    internal fun resolveApprovedSigningKey(
        expectedSigningKey: String,
        expectedStoreIndexUrl: String?,
        approvedStores: List<ExtensionStore>,
    ): String? {
        if (!isValidExtensionSigningKey(expectedSigningKey)) return null
        val trustedStores = approvedStores.filter { it.isTrustedForExtensions }
        if (expectedStoreIndexUrl != null) {
            val store = approvedStores.firstOrNull { it.indexUrl.equals(expectedStoreIndexUrl, ignoreCase = true) }
            if (store != null) {
                return store.takeIf { it.isTrustedForExtensions }?.signingKey
                    ?.takeIf { it.equals(expectedSigningKey, ignoreCase = true) }
            }
            // The store may have moved since the extension was listed. Its key decides then: the APK must
            // still be signed by a key the user approved.
            return trustedStores
                .firstOrNull { it.signingKey.equals(expectedSigningKey, ignoreCase = true) }
                ?.signingKey
        }
        if (expectedSigningKey.equals(KOMIKKU_SIGNATURE, ignoreCase = true)) {
            return KOMIKKU_SIGNATURE
        }
        return trustedStores
            .firstOrNull { it.signingKey.equals(expectedSigningKey, ignoreCase = true) }
            ?.signingKey
    }

    fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
    }

    fun extractSignatureHashes(pkgInfo: PackageInfo): List<String>? {
        val rawSignatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        }
        val hashes = rawSignatures
            ?.map { Hash.sha256(it.toByteArray()).lowercase() }
            ?.toList()
        return hashes?.takeIf { it.isNotEmpty() }
    }

    private fun hasMultipleSigners(pkgInfo: PackageInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.signingInfo?.hasMultipleSigners() == true
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo.signatures?.size ?: 0) > 1
        }
    }
}
