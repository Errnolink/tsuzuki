package dev.errnolink.tsuzuki.polish

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.tachiyomi.data.sync.SyncManager
import mihon.domain.extension.model.NO_SIGNING_KEY
import org.junit.Test
import tachiyomi.data.Database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The repositories after a restore, the question that approves one, and the extension rows of sync. */
class RenderExtensionTrustTest : RenderScenes() {
    private val sync get() = Injekt.get<SyncPreferences>()

    @Test
    fun render() = render(
        listOf(
            Scene("extension-stores", LightDark) { stores() },
            Scene("extension-store-approve", LightDark) {
                stores().apply {
                    check(tap("Harbor extensions")) { "No waiting repository" }
                    settle(30)
                }
            },
            Scene("extension-sync", LightDark, undo = { sync.syncService().delete(); sync.syncExtensions().delete() }) {
                sync.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
                // The two rows below it only show while extensions sync.
                sync.syncExtensions().set(true)
                settings("Backup & sync").apply {
                    check(reveal("Allow synced extension installs")) { "No row for synced installs" }
                    scrollPage(300f)
                    settle(20)
                }
            },
        ),
    )

    private fun stores(): Window {
        store("lantern", "Lantern extensions", "a1".repeat(32), approved = true)
        store("harbor", "Harbor extensions", "b2".repeat(32), approved = false)
        store("quiet", "Quiet extensions", NO_SIGNING_KEY, approved = false)
        return screen(ExtensionStoresScreen())
    }

    private fun store(id: String, name: String, key: String, approved: Boolean) {
        Injekt.get<Database>().extension_storeQueries.upsert(
            indexUrl = "https://$id.example/index.json", name = name, badgeLabel = "", signingKey = key,
            contactWebsite = "https://$id.example", contactDiscord = null, isLegacy = false, extensionListUrl = null, approved = approved,
        )
    }
}
