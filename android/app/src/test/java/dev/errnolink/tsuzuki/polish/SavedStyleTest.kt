package dev.errnolink.tsuzuki.polish

import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.PreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.sink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** The app had five looks. What a phone, a backup or a sync still knows of the others changes nothing: Blend opens. */
class SavedStyleTest : RenderScenes() {
    private val store get() = Injekt.get<PreferenceStore>()

    @After
    fun reset() {
        Window.closeAll()
        store.getString(STYLE).delete()
        store.getString(READER_BAR).delete()
    }

    /** The first screen and a settings page, as they are on the glass. */
    private fun looks(): List<IntArray> = listOf(tab(HomeScreen.Tab.Library()), screen(eu.kanade.tachiyomi.ui.setting.SettingsScreen())).map { window ->
        window.settleImages()
        val picture = window.shot()
        IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
            .also { picture.recycle(); window.close() }
    }

    private fun assertSame(from: String, blend: List<IntArray>, found: List<IntArray>) = blend.zip(found).forEachIndexed { screen, (a, b) ->
        assertEquals("$from, screen $screen: pixels that differ from Blend", 0, a.indices.count { a[it] != b[it] })
    }

    /** Written the way a backup file and a sync both arrive. */
    private fun restore(value: PreferenceValue, isSync: Boolean) = runBlocking {
        val file = File(app.cacheDir, "old.proto.gz")
        val backup = Backup(backupPreferences = listOf(BackupPreference(STYLE, value), BackupPreference(READER_BAR, StringPreferenceValue("Capsule"))))
        file.sink().gzip().buffer().use { it.write(ProtoBuf.encodeToByteArray(Backup.serializer(), backup)) }
        assertEquals(emptyList<Any>(), BackupRestorer(app, notifier = null, isSync = isSync).restore(Uri.fromFile(file), RestoreOptions()))
    }

    @Test
    fun `a saved style of any name opens as Blend, also from a backup and a sync`() {
        Window.configure(Look.Light)
        store.getString(STYLE).set("blend")
        val blend = looks()

        store.getString(STYLE).delete()
        assertSame("nothing saved", blend, looks())
        for (id in listOf("current", "ink", "gallery", "shelf", "never-heard-of")) {
            store.getString(STYLE).set(id)
            assertSame("saved $id", blend, looks())
        }
        for (isSync in listOf(false, true)) for (id in listOf("ink", "shelf")) {
            store.getString(STYLE).delete()
            restore(StringPreferenceValue(id), isSync)
            assertEquals("the restore really wrote it", id, store.getString(STYLE).get())
            assertSame("restored $id, sync=$isSync", blend, looks())
        }
        // Not even a number under the old name is read.
        store.getString(STYLE).delete()
        restore(IntPreferenceValue(3), isSync = false)
        assertSame("restored a number", blend, looks())
    }

    private companion object {
        const val STYLE = "pref_style"
        const val READER_BAR = "pref_beta_reader_bar_style"
    }
}
