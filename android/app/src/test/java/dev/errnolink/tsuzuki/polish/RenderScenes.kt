package dev.errnolink.tsuzuki.polish

import android.content.Context
import android.content.Intent
import cafe.adriel.voyager.core.screen.Screen
import dev.errnolink.tsuzuki.preference.DetailsHeader
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.library.LibraryMenuPullDownState
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** One picture of one screen. [open] leaves the window on that screen; [undo] restores shared state. */
internal class Scene(
    val name: String,
    val looks: List<Look> = Look.entries - Look.HugeText,
    val main: Boolean = false,
    val pageIsContent: Boolean = false,
    val waitForImages: Boolean = true,
    val undo: () -> Unit = {},
    val open: () -> Window,
)

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
abstract class RenderScenes {
    internal val app get() = RuntimeEnvironment.getApplication() as RenderApplication

    internal fun render(scenes: List<Scene>) {
        assumeTrue("Renders run only with -Ppolish.render=<folder>", System.getProperty("polish.render").let { it != null && it != "ideas" })
        val only = System.getProperty("polish.only")?.split(',')
        val looks = System.getProperty("polish.looks")?.split(',')
        val rooms = System.getProperty("polish.sizes")?.split(',')?.map { name -> Room.entries.first { it.folder == name } } ?: listOf(Room.Phone)
        val rows = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val faults = mutableListOf<String>()
        for (room in rooms) scenes.filter { only == null || it.name in only }.forEach { scene ->
            scene.looks.filter { looks == null || it.suffix in looks }.forEach { look ->
                val id = if (room == Room.Phone) "${scene.name}-${look.suffix}" else "${room.folder}/${scene.name}-${look.suffix}"
                val started = System.currentTimeMillis()
                try {
                    Window.configure(look, room)
                    val window = scene.open()
                    if (scene.waitForImages) window.settleImages()
                    window.save(File(System.getProperty("polish.out"), "$id.png"))
                    faults += window.faults().map { "$id\t$it" }
                    val m = window.measure(scene.pageIsContent)
                    rows += listOf(
                        scene.name, look.suffix, if (scene.main) "main" else "other", "%.1f".format(m.covers), "%.1f".format(m.reading),
                        "%.1f".format(m.controls), "%.1f".format(m.rest), m.coverWidth, m.coverHeight, m.titles,
                    ).joinToString("\t")
                    println("NOTE $id ${System.currentTimeMillis() - started} ms")
                    window.close()
                } catch (e: Throwable) {
                    failures += "$id: $e"
                    Window.last()?.let { it.save(File(System.getProperty("polish.out"), "failed/$id.png")) }
                    println("NOTE $id failed: ${e.stackTraceToString().lines().take(14).joinToString(" | ")}")
                } finally {
                    Window.closeAll()
                    // The app keeps its menu open while the screen turns.
                    LibraryMenuPullDownState.close()
                    scene.undo()
                }
            }
        }
        File(System.getProperty("polish.tables")).apply { mkdirs() }.resolve("${javaClass.simpleName}.tsv").writeText(rows.joinToString("\n", postfix = "\n"))
        // Beside the pictures' table, not in it: a list to go through, not a verdict.
        File(System.getProperty("polish.tables")).resolveSibling("faults").apply { mkdirs() }.resolve("${javaClass.simpleName}.tsv").writeText(faults.joinToString("\n", postfix = "\n"))
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }

    // Ways to reach a screen. Each goes through the app's own navigation.

    internal fun tab(tab: HomeScreen.Tab): Window = Window.home().apply {
        settle(20)
        CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(tab) }
        settle(20)
    }

    internal fun screen(screen: Screen): Window = Window.home().apply { settle(12); push(screen); settle(20) }

    internal fun reader(mangaId: Long, number: Int, menus: Boolean = true): Window {
        val chapter = runBlocking { Injekt.get<GetChaptersByMangaId>().await(mangaId).first { it.chapterNumber == number.toDouble() } }
        return Window.open(ReaderActivity::class.java, ReaderActivity.newIntent(app, mangaId, chapter.id)).apply {
            settle(45)
            (activity as ReaderActivity).viewModel.showMenus(menus)
            settle(30)
        }
    }

    /** Settings through its own host, then one row, the way a reader gets there. */
    internal fun settings(row: String? = null): Window = screen(SettingsScreen()).apply {
        if (row != null) {
            check(tap(row, opensScreen = true)) { "No settings row $row" }
            settle(20)
        }
    }
    internal fun mode(mode: SourceMode) { SampleSource.mode = mode; File(app.cacheDir, "listings").deleteRecursively() }

    /** Chapters of three titles from three sources, or of [titles] only, the first of each half way when [running]. */
    internal fun queueDownloads(titles: List<Pair<Long, Int>> = listOf(3L to 4, 7L to 2, 11L to 3), running: Boolean = false): List<Download> = runBlocking {
        val downloads = titles.flatMap { (mangaId, count) ->
            val manga = Injekt.get<GetManga>().await(mangaId)!!
            val source = app.sources.first { it.id == manga.source }
            Injekt.get<GetChaptersByMangaId>().await(mangaId).filterNot { it.read }.sortedBy { it.chapterNumber }.take(count)
                .map { Download(source, manga, it) }
        }
        Injekt.get<DownloadManager>().addDownloadsToStartOfQueue(downloads)
        val leaders = if (running) downloads.distinctBy { it.source.id } else downloads.take(1)
        leaders.forEachIndexed { index, download ->
            download.pages = List(24) { Page(it, "", "").apply { if (it < 14 - index * 5) { status = Page.State.Ready; progress = 100 } } }
            download.status = Download.State.DOWNLOADING
        }
        if (running) markDownloaderRunning()
        downloads
    }

    /** No worker runs here, so its record says it does. */
    private fun markDownloaderRunning() {
        val works = androidx.work.WorkManager.getInstance(app)
        // Room is no dependency of the app, so its database is reached by name.
        fun Any.call(name: String) = javaClass.methods.first { it.name == name && it.parameterCount == 0 }.apply { isAccessible = true }.invoke(this)!!
        val dao = works.call("getWorkDatabase").call("workSpecDao")
        val setState = dao.javaClass.methods.first { it.name == "setState" }.apply { isAccessible = true }
        repeat(200) {
            works.getWorkInfosForUniqueWork("Downloader").get().firstOrNull()?.let { work ->
                Thread { setState.invoke(dao, androidx.work.WorkInfo.State.RUNNING, work.id.toString()) }.apply { start(); join() }
                return
            }
            Thread.sleep(10)
        }
        error("the download work was never recorded")
    }

    internal fun forgetDownloads() {
        Injekt.get<DownloadManager>().clearQueue()
        Injekt.get<tachiyomi.domain.download.service.DownloadPreferences>().pausedSources().delete()
    }

    internal fun solidChrome(on: Boolean) {
        app.getSharedPreferences("tsuzuki_glass", Context.MODE_PRIVATE).edit()
            .putFloat("tint_strength", if (on) 1f else 0.5f).putBoolean("liquid", !on).commit()
        if (!on) app.getSharedPreferences("tsuzuki_glass", Context.MODE_PRIVATE).edit().clear().commit()
    }

    internal fun detailsHeader(header: DetailsHeader?) = Injekt.get<TsuzukiPreferences>().detailsHeader().let { if (header == null) it.delete() else it.set(header) }

    internal companion object {
        val Light = listOf(Look.Light)
        val LightDark = listOf(Look.Light, Look.Dark)
        val SettingsPages = listOf(
            "settings-appearance" to "Appearance", "settings-library" to "Library", "settings-reader" to "Reader",
            "settings-downloads" to "Downloads & storage", "settings-tracking" to "Trackers", "settings-browse" to "Browse & sources",
            "settings-data" to "Backup & sync",
        )
    }
}
