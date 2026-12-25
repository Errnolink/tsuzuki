package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.library.LibraryMenuPullDownState
import exh.favorites.FavoritesSyncHelper
import exh.favorites.FavoritesSyncStatus
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The favorites sync in the Library's menu, its question, and the sheet while it runs. */
class RenderFavoritesSyncTest : RenderScenes() {
    private val looks = LightDark + Look.LargestText
    private val preferences get() = Injekt.get<ExhPreferences>()

    private fun library(status: FavoritesSyncStatus = FavoritesSyncStatus.Idle, account: Boolean = true): Window {
        mockkConstructor(FavoritesSyncHelper::class)
        every { anyConstructed<FavoritesSyncHelper>().status } returns MutableStateFlow(status)
        preferences.isHentaiEnabled().set(account)
        preferences.enableExhentai().set(account)
        preferences.exhShowSettingsUploadWarning().set(false)
        preferences.exhShowSyncIntro().set(false)
        return Window.home().apply { settle(20); settleImages() }
    }

    private fun Window.menu() = apply { LibraryMenuPullDownState.open(); settle(40) }

    private fun undo() {
        unmockkConstructor(FavoritesSyncHelper::class)
        preferences.isHentaiEnabled().delete()
        preferences.enableExhentai().delete()
        preferences.exhShowSyncIntro().delete()
        preferences.exhShowSettingsUploadWarning().delete()
    }

    private fun scene(name: String, open: () -> Window) = Scene(name, looks, undo = ::undo, open = open)

    @Test
    fun render() = render(
        listOf(
            scene("sync-menu") { library().menu().apply { check(nodes().any { "Sync EH favorites" in it.label() }) } },
            scene("sync-menu-off") { library(account = false).menu().apply { check(nodes().none { "Sync EH favorites" in it.label() }) } },
            scene("sync-question") { library().menu().apply { check(tap("Sync EH favorites")); settle(40) } },
            scene("sync-running") {
                library(FavoritesSyncStatus.Processing.AddingGalleryToLocal(3, 12, isThrottling = false, title = "Quiet Harbour")).apply { settle(30) }
            },
            scene("sync-writing") { library(FavoritesSyncStatus.Processing.RemovingGalleryFromLocal(1, 2)).apply { settle(30) } },
        ),
    )
}
