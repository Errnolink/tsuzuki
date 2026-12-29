package eu.kanade.tachiyomi.extension.api

import android.content.Context
import eu.kanade.domain.extension.interactor.RefreshExtensionStores
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.findAvailable
import eu.kanade.tachiyomi.extension.model.isOutdatedComparedTo
import exh.source.BlacklistedSources
import exh.source.ExhPreferences
import kotlinx.coroutines.flow.first
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.time.Instant
import kotlin.time.Duration.Companion.days

internal class ExtensionApi {

    private val repository: ExtensionStoreRepository by injectLazy()

    private val preferenceStore: PreferenceStore by injectLazy()
    private val refreshExtensionStores: RefreshExtensionStores by injectLazy()
    private val extensionManager: ExtensionManager by injectLazy()

    // SY -->
    private val sourcePreferences: SourcePreferences by injectLazy()
    // SY <--

    private val lastExtCheck: Preference<Long> by lazy {
        preferenceStore.getLong(Preference.appStateKey("last_ext_check"), 0)
    }

    suspend fun enabledStores(): List<mihon.domain.extension.model.ExtensionStore> {
        val disabled = sourcePreferences.disabledRepos().get()
        return repository.getAll().filter { it.isTrustedForExtensions && it.indexUrl !in disabled }
    }

    suspend fun findExtensions(onFailure: (Throwable) -> Unit = {}): List<Extension.Available> {
        // KMK -->
        val disabledRepos = sourcePreferences.disabledRepos().get()
        // KMK <--
        return withIOContext {
            repository.fetchExtensions(
                // KMK -->
                disabledRepos,
                onFailure,
                // KMK <--
            )
        }
    }

    suspend fun checkForUpdates(
        context: Context,
        fromAvailableExtensionList: Boolean = false,
    ): List<Extension.Installed>? {
        // Limit checks to once a day at most
        if (!fromAvailableExtensionList &&
            Instant.now().toEpochMilli() < lastExtCheck.get() + 1.days.inWholeMilliseconds
        ) {
            return null
        }

        refreshExtensionStores()

        val extensions = if (fromAvailableExtensionList) {
            extensionManager.availableExtensionsFlow.value
        } else {
            findExtensions().also { lastExtCheck.set(Instant.now().toEpochMilli()) }
        }

        // SY -->
        val blacklistEnabled = sourcePreferences.enableSourceBlacklist().get()
        val integrated = Injekt.get<ExhPreferences>().isHentaiEnabled().get()
        // SY <--

        val installedExtensions = withIOContext {
            extensionManager.isInitialized.first { it }
            extensionManager.loadedExtensions()
        }
            // SY -->
            .filterNot { BlacklistedSources.isBlacklisted(it, blacklistEnabled, integrated) }
        // SY <--

        val extensionsWithUpdate = mutableListOf<Extension.Installed>()
        for (installedExt in installedExtensions) {
            // KMK -->
            // Match on package name and signing key: other stores can publish the same package name
            val availableExt = installedExt.findAvailable(extensions) ?: continue
            if (installedExt.isOutdatedComparedTo(availableExt)) {
                // KMK <--
                extensionsWithUpdate.add(installedExt)
            }
        }

        if (extensionsWithUpdate.isNotEmpty()) {
            ExtensionUpdateNotifier(context).promptUpdates(extensionsWithUpdate.map { it.name })
        }

        return extensionsWithUpdate
    }
}
