package dev.errnolink.tsuzuki.work

import android.app.Application
import android.net.Uri
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.track.TrackerManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AutoBackupFileTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val previous = Injekt
    private lateinit var dir: File
    private val old = (1..4).map { "${BuildConfig.APPLICATION_ID}_2026-12-0${it}_10-00.tachibk" }

    @Before
    fun setUp() {
        dir = File(app.cacheDir, "autobackup").apply { deleteRecursively(); mkdirs() }
        old.forEach { File(dir, it).writeText("good") }
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<SourceManager>(mockk(relaxed = true))
        Injekt.addSingleton<TrackerManager>(mockk(relaxed = true))
        mockkConstructor(BackupFileValidator::class)
        every { anyConstructed<BackupFileValidator>().validate(any<Uri>()) } returns mockk()
    }

    @After
    fun tearDown() {
        Injekt = previous
        unmockkAll()
    }

    private fun files() = dir.list()!!.sorted()

    /** Stops the backup while it reads the library, as WorkManager does. Returns the files at that moment. */
    private fun stopped(): List<String> = runBlocking {
        val reached = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            creator { reached.complete(Unit); awaitCancellation() }.backup(Uri.fromFile(dir), BackupOptions(appSettings = false))
        }
        reached.await()
        files().also { job.cancelAndJoin() }
    }

    @Test
    fun `a stopped backup leaves no file and costs no older one`() {
        stopped()
        assertEquals(old, files())
    }

    @Test
    fun `a killed backup does not pass for a complete one`() {
        val atThatMoment = stopped().filter { it.endsWith(".tachibk") }
        assertEquals(old, atThatMoment)
    }

    @Test
    fun `a stopped backup does not take the one of the same minute along`() {
        val names = (0L..1L).map { minute ->
            val date = java.util.Date(System.currentTimeMillis() + minute * 60_000)
            "${BuildConfig.APPLICATION_ID}_${java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.ENGLISH).format(date)}.tachibk"
        }
        names.forEach { File(dir, it).writeText("good") }
        stopped()
        names.forEach { assertTrue(it, File(dir, it).exists() && File(dir, it).readText() == "good") }
    }

    @Test
    fun `a complete backup takes the place of the oldest and clears what a killed one left`() {
        File(dir, "tsuzuki_backup.part").writeText("half")
        val uri = runBlocking { creator { emptyList() }.backup(Uri.fromFile(dir), BackupOptions(appSettings = false)) }
        val new = File(Uri.parse(uri).path!!)
        assertEquals(old.drop(1) + new.name, files())
        assertTrue(new.length() > 0)
    }

    private fun creator(library: suspend () -> List<tachiyomi.domain.manga.model.Manga>) = BackupCreator(
        context = app,
        isAutoBackup = true,
        parser = ProtoBuf,
        getFavorites = mockk { coEvery { await() } coAnswers { library() } },
        backupPreferences = mockk(relaxed = true),
        mangaRepository = mockk { coEvery { getReadMangaNotInLibrary() } returns emptyList() },
        categoriesBackupCreator = mockk { coEvery { this@mockk.invoke() } returns listOf(BackupCategory(name = "Reading")) },
        mangaBackupCreator = mockk { coEvery { this@mockk.invoke(any(), any()) } returns emptyList() },
        preferenceBackupCreator = mockk {
            every { createApp(any()) } returns emptyList()
            every { createSource(any()) } returns emptyList()
        },
        extensionStoresBackupCreator = mockk { coEvery { this@mockk.invoke(any()) } returns emptyList() },
        sourcesBackupCreator = mockk { every { this@mockk.invoke(any()) } returns emptyList() },
        feedBackupCreator = mockk { coEvery { this@mockk.invoke() } returns emptyList() },
        savedSearchBackupCreator = mockk { coEvery { this@mockk.invoke() } returns emptyList() },
        getMergedManga = mockk { coEvery { await() } returns emptyList() },
    )
}
