package dev.errnolink.tsuzuki.polish

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The header that settings and other pages of rows share, at rest and with rows at every height under it. */
class RenderHeaderTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    /** Reads the glass switch of Appearance, which chooses between the two ways the blur is drawn. */
    private fun liquid(on: Boolean) { app.getSharedPreferences("tsuzuki_glass", Context.MODE_PRIVATE).edit().putBoolean("liquid", on).commit() }

    private fun page(row: String, dp: Int): Window = settings().apply {
        // Large text on a phone on its side leaves some rows below the edge.
        check(reveal(row) && tap(row, opensScreen = true)) { "No settings row $row" }
        settle(20)
        if (dp > 0) scrollPage(dp.toFloat())
        settle(20)
    }

    /** With a server there are enough rows to scroll. */
    private fun server(on: Boolean) {
        val service = Injekt.get<SyncPreferences>().syncService()
        if (on) service.set(SyncManager.SyncService.SYNCYOMI.value) else service.delete()
    }

    @Test
    fun header() = render(
        listOf(0, 90, 150, 168).map { dp -> Scene("header-library-$dp", looks) { page("Library", dp) } } +
            listOf(0, 90, 265).map { dp -> Scene("header-data-$dp", looks, undo = { server(false) }) { server(true); page("Backup & sync", dp) } } +
            Scene("header-extensions", looks) { screen(ExtensionsScreen()).apply { scrollPage(120f); settle(20) } } +
            Scene("header-title", looks) { screen(MangaScreen(1L)).apply { settleImages(); scrollPage(520f); settle(20) } } +
            listOf(150, 168).map { dp -> Scene("header-plain-glass-$dp", looks, undo = { liquid(true) }) { liquid(false); page("Library", dp) } },
    )
}
