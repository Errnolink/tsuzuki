package dev.errnolink.tsuzuki.mangadex

import exh.source.MANGADEX_IDS
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.data.DatabaseHandler

/**
 * Takes the slash off the end of MangaDex addresses that an old Neko backup left in the library, see
 * [dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper]. Runs on every app update, since it changes nothing once
 * the addresses are plain. A second copy that was only looked at makes room; one that was added or read stays, and
 * so does the one with the slash.
 */
class PlainMangaDexUrlMigration : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val handler = migrationContext.get<DatabaseHandler>() ?: return false
        handler.await(inTransaction = true) {
            mangasQueries.deleteUnusedPlainTwins(MANGADEX_IDS)
            mangasQueries.plainMangaUrls(MANGADEX_IDS)
            mergedQueries.plainMangaUrls(MANGADEX_IDS)
        }
        return true
    }
}
