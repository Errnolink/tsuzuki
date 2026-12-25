package dev.errnolink.tsuzuki.data.backup

import android.app.Application
import android.util.Log
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.work.Configuration
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import eu.kanade.domain.DomainModule
import eu.kanade.domain.KMKDomainModule
import eu.kanade.domain.SYDomainModule
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.di.SYPreferenceModule
import org.robolectric.Shadows.shadowOf
import tachiyomi.data.Database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.Executors

/**
 * The app's own modules, with the permission a phone gives every app for its own receivers, no background jobs, and
 * the system's database in place of the packed one, whose native part only runs on a phone.
 */
class WholeApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration =
        Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).setExecutor { }.setTaskExecutor(Executors.newFixedThreadPool(2)).build()

    override fun onCreate() {
        super.onCreate()
        shadowOf(this).grantPermissions("$packageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this))
        Injekt.addSingletonFactory<SqlDriver> {
            AndroidSqliteDriver(Database.Schema, this, "tachiyomi.db", FrameworkSQLiteOpenHelperFactory())
        }
        Injekt.importModule(DomainModule())
        Injekt.importModule(KMKDomainModule())
        Injekt.importModule(SYPreferenceModule(this))
        Injekt.importModule(SYDomainModule())
    }
}
