package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.sync.SyncTrouble
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncManager
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RenderSyncTroubleTest : RenderScenes() {
    private val preferences get() = Injekt.get<SyncPreferences>()

    @Test
    fun syncTrouble() = render(
        SyncTrouble.entries.map { trouble -> Scene("sync-trouble-${trouble.name.lowercase()}", LightDark, undo = ::undo) { open(trouble.name) } } +
            Scene("sync-titles-missing", LightDark, undo = ::undo) { open("", titlesMissing = true) } +
            Scene("sync-working", LightDark, undo = ::undo) { open("") },
    )

    private fun open(trouble: String, titlesMissing: Boolean = false): Window {
        preferences.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        preferences.configureServer("http://192.168.1.5:10001", "key", "Desk PC")
        preferences.syncTrouble.set(trouble)
        preferences.titlesMissing.set(titlesMissing)
        return settings("Backup & sync").apply {
            val row = "Service"
            check(reveal(row)) { "No row $row" }
            scrollPage((words { it == row }.first().bottom - activity.window.decorView.height / 2f) / density)
            settle(20)
        }
    }

    private fun undo() {
        preferences.configureServer("", "")
        preferences.syncService().delete()
        preferences.forgetTrouble()
    }
}
