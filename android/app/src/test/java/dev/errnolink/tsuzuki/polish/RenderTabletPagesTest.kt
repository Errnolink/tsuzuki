package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.mangadex.MangaDexLookupScreen
import dev.errnolink.tsuzuki.ui.browse.AddSourcesScreen
import dev.errnolink.tsuzuki.ui.browse.SourceMigrationScreen
import dev.errnolink.tsuzuki.ui.more.TsuzukiBatchAddScreen
import dev.errnolink.tsuzuki.ui.more.about.TsuzukiOpenSourceLicensesScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiAppLanguageScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiClearDatabaseScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiCreateBackupScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSyncSettingsSelector
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSyncTriggerOptionsScreen
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterScreen
import eu.kanade.tachiyomi.ui.browse.migration.search.MigrateSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.SourcesFilterScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.category.biometric.BiometricTimesScreen
import eu.kanade.tachiyomi.ui.category.genre.SortTagScreen
import eu.kanade.tachiyomi.ui.category.sources.SourceCategoryScreen
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.ui.stats.StatsScreen
import eu.kanade.tachiyomi.util.system.GLUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import mihon.feature.migration.config.MigrationConfigScreen
import mihon.feature.upcoming.UpcomingScreen
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.security.Provider
import java.security.Security

private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

/** The pages one step further, which no other render opens on a wide window. */
class RenderTabletPagesTest : RenderScenes() {
    private val source get() = app.sources.first().id

    /** The key store and the graphics driver of a device, which settings ask for and this machine does not have. */
    @Before
    fun standIns() {
        Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "For tests") {
            init { put("KeyStore.AndroidKeyStore", "sun.security.pkcs12.PKCS12KeyStore") }
        })
        mockkObject(GLUtil)
        every { GLUtil.DEVICE_TEXTURE_LIMIT } returns 8192
        every { GLUtil.CUSTOM_TEXTURE_LIMIT_OPTIONS } returns listOf(8192, 4096, 2048)
    }

    @After
    fun remove() {
        unmockkObject(GLUtil)
        Security.removeProvider("AndroidKeyStore")
    }

    @Test
    fun render() = render(
        listOf(
            "source" to { screen(BrowseSourceScreen(source, null)) },
            "source-feed" to { screen(SourceFeedScreen(source)) },
            "add-sources" to { screen(AddSourcesScreen()) },
            "source-migration" to { screen(SourceMigrationScreen()) },
            "sources-filter" to { screen(SourcesFilterScreen()) },
            "extension-filter" to { screen(ExtensionFilterScreen()) },
            "extension-stores" to { screen(ExtensionStoresScreen()) },
            "migrate-search" to { screen(MigrateSearchScreen(2)) },
            "migration-config" to { screen(MigrationConfigScreen(2)) },
            "mangadex-lookup" to { screen(MangaDexLookupScreen()) },
            "upcoming" to { screen(UpcomingScreen()) },
            "stats" to { screen(StatsScreen()) },
            "categories" to { screen(CategoryScreen()) },
            "source-categories" to { screen(SourceCategoryScreen()) },
            "sort-tags" to { screen(SortTagScreen()) },
            "lock-times" to { screen(BiometricTimesScreen()) },
            "batch-add" to { screen(TsuzukiBatchAddScreen) },
            "licenses" to { screen(TsuzukiOpenSourceLicensesScreen()) },
            "language" to { screen(TsuzukiAppLanguageScreen()) },
            "clear-database" to { screen(TsuzukiClearDatabaseScreen()) },
            "backup" to { screen(TsuzukiCreateBackupScreen()) },
            "sync-what" to { screen(TsuzukiSyncSettingsSelector()) },
            "sync-when" to { screen(TsuzukiSyncTriggerOptionsScreen()) },
            "settings-search" to { settings().apply { check(tap("Search", opensScreen = true)); settle(20) } },
            "onboarding" to { screen(OnboardingScreen()) },
        ).map { (name, open) -> Scene(name, looks, open = open) } +
            listOf("Appearance", "Reader", "Downloads & storage", "Backup & sync", "Browse & sources", "Trackers", "Security & privacy", "Advanced", "About").map { row ->
                // Below the fold of a phone on its side.
                Scene("settings-${row.substringBefore(' ').lowercase()}", looks) { settings().apply { check(reveal(row)); check(tap(row, opensScreen = true)); settle(20) } }
            },
    )
}
