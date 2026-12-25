package dev.errnolink.tsuzuki.polish

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import dev.errnolink.tsuzuki.ui.settings.SettingsData
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsBrowseScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsDownloadScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsLibraryScreen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsReaderScreen
import dev.errnolink.tsuzuki.ui.settings.findSettings
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.Preference.PreferenceItem
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import tachiyomi.core.common.preference.Preference as Stored

/**
 * Every row of the Library, Reader, Downloads and Browse settings, against the record made when these pages still
 * borrowed their rows: group, order, words, key, choices, what is on offer, where a row leads, what a search finds.
 * A wanted change of a row belongs in the record too: the failing test writes the new one to build/settings-rows.txt.
 */
class SettingsRowsTest : RenderScenes() {
    private val pages = listOf(TsuzukiSettingsLibraryScreen, TsuzukiSettingsReaderScreen, TsuzukiSettingsDownloadScreen, TsuzukiSettingsBrowseScreen)
    private val before = mutableMapOf<Stored<*>, Any?>()
    private val probe = Probe(pages)
    private val out = StringBuilder()

    @Before fun phoneParts() = lendPhoneParts()

    @After fun putBack() {
        before.forEach { (stored, value) -> if (value == null) stored.delete() else stored.put(value) }
        Window.closeAll()
        takePhonePartsBack()
    }

    @Test fun rowsStayAsTheyAre() {
        Window.configure(Look.Light, Room.Phone)
        write("As installed", open(), search = true, leads = true)
        Window.closeAll()
        RuntimeEnvironment.setQualifiers("+de")
        write("As installed, in German", open())
        Window.closeAll()
        Window.configure(Look.Light, Room.Phone)
        some()
        val window = open()
        write("Some chosen", window)
        turnOver()
        window.settle(20)
        write("Turned over", window)
        window.sideEffects()

        val rows = out.toString()
        val record = javaClass.getResource("/settings-rows.txt")?.readText()
        if (record != rows) File("build/settings-rows.txt").writeText(rows)
        assertEquals(record, rows)
        assertTrue("The record holds the pages", rows.lines().count { it.startsWith("    ") } > 400)
    }

    private fun open() = screen(probe).apply { settle(20) }

    private fun items() = pages.flatMap { page ->
        probe.rows.getValue(page).flatMap { if (it is Preference.PreferenceGroup) it.preferenceItems else listOf(it as PreferenceItem<*, *>) }
    }

    /** Choices that let rows appear and go: an interval, categories in and out, no tap zones, single pages. */
    private fun some() {
        val categories = runBlocking { Injekt.get<GetCategories>().await() }.filterNot { it.isSystemCategory }.map { it.id.toString() }
        check(categories.size > 1)
        val library = Injekt.get<LibraryPreferences>()
        val downloads = Injekt.get<DownloadPreferences>()
        val reader = Injekt.get<ReaderPreferences>()
        library.autoUpdateInterval().change(24)
        library.updateCategories().change(setOf(categories[0]))
        library.updateCategoriesExclude().change(setOf(categories[1]))
        downloads.downloadNewChapters().change(true)
        downloads.downloadNewChapterCategories().change(setOf(categories[1]))
        downloads.downloadNewChapterCategoriesExclude().change(setOf(categories[0]))
        reader.navigationModePager().change(5)
        reader.navigationModeWebtoon().change(5)
        reader.pageLayout().change(0)
        reader.flashOnPageChange().change(true)
        reader.dualPageSplitWebtoon().change(true)
        reader.readWithVolumeKeys().change(true)
    }

    /** Every switch the other way, every list on its last choice. */
    private fun turnOver() = items().forEach { row ->
        when (row) {
            is PreferenceItem.SwitchPreference -> row.preference.change(!row.preference.get())
            is PreferenceItem.ListPreference<*> -> row.preference.remember().put(row.entries.keys.last()!!)
            is PreferenceItem.MultiSelectListPreference -> row.preference.change(row.entries.keys.toSet())
            else -> Unit
        }
    }

    private fun write(state: String, window: Window, search: Boolean = false, leads: Boolean = false) {
        pages.forEach { page ->
            out.appendLine("$state: ${page.javaClass.simpleName}")
            probe.rows.getValue(page).forEach { row ->
                if (row is Preference.PreferenceGroup) {
                    out.appendLine("  [${row.title}] ${on(row.enabled)}")
                    row.preferenceItems.forEach { out.appendLine("    " + line(it)) }
                } else {
                    out.appendLine("  " + line(row as PreferenceItem<*, *>))
                }
            }
        }
        if (search) {
            val index = pages.map { SettingsData(it.javaClass.simpleName, it, probe.rows.getValue(it)) }
            listOf("e", "a", "chapters", "page", "library").forEach { words ->
                out.appendLine("Search for $words")
                findSettings(words, index).forEach { out.appendLine("    ${it.title} | ${it.sectionTitle} | ${it.highlightKey}") }
            }
        }
        if (leads) {
            out.appendLine("Where rows lead")
            items().filterIsInstance<PreferenceItem.TextPreference>().filter { it in leading() }.forEach { row ->
                val navigator = window.navigator()
                row.onClick!!()
                val to = navigator.lastItem
                out.appendLine("    ${row.title} > ${if (to === probe) "stays" else to.javaClass.name}")
                if (to !== probe) navigator.pop()
            }
        }
    }

    /** The rows of the Library and Browse settings: those of Downloads clear a cache. */
    private fun leading() = listOf(TsuzukiSettingsLibraryScreen, TsuzukiSettingsBrowseScreen)
        .flatMap { probe.rows.getValue(it) }.filterIsInstance<Preference.PreferenceGroup>().flatMap { it.preferenceItems }

    /** Splitting and turning double pages exclude each other: one switch puts the other out. */
    private fun Window.sideEffects() {
        out.appendLine("What a switch of the reader changes besides itself")
        val reader = Injekt.get<ReaderPreferences>()
        val pairs = listOf(reader.dualPageSplitPaged(), reader.dualPageRotateToFit(), reader.dualPageSplitWebtoon(), reader.dualPageRotateToFitWebtoon())
        val switches = probe.rows.getValue(TsuzukiSettingsReaderScreen).filterIsInstance<Preference.PreferenceGroup>()
            .flatMap { it.preferenceItems }.filterIsInstance<PreferenceItem.SwitchPreference>()
        switches.forEach { row ->
            pairs.forEach { it.change(true) }
            val answer = runBlocking { row.onValueChanged(true) }
            out.appendLine("    ${row.preference.key()}: $answer, off ${pairs.filterNot { it.get() }.map { it.key() }}")
        }
    }

    private fun on(enabled: Boolean) = if (enabled) "on" else "off"

    private fun line(row: PreferenceItem<*, *>): String {
        val what = when (row) {
            is PreferenceItem.SwitchPreference -> "${row.preference.key()} default ${row.preference.defaultValue()}"
            is PreferenceItem.ListPreference<*> -> "${row.preference.key()} default ${row.preference.defaultValue()} ${row.entries}"
            is PreferenceItem.MultiSelectListPreference -> "${row.preference.key()} default ${row.preference.defaultValue().sorted()} ${row.entries}"
            is PreferenceItem.SliderPreference -> "${row.value} ${row.valueString} in ${row.valueRange} steps ${row.steps}"
            else -> ""
        }
        return listOf(row.javaClass.simpleName, on(row.enabled), row.title, row.subtitle, probe.below[row], what)
            .joinToString(" | ") { it.toString().replace("\n", "\\n") }.trim()
    }

    private fun <T> Stored<T>.remember(): Stored<T> = apply { if (before.keys.none { it.key() == key() }) before[this] = if (isSet()) get() else null }
    private fun <T> Stored<T>.change(value: T) = remember().set(value)

    @Suppress("UNCHECKED_CAST")
    private fun Stored<*>.put(value: Any) = (this as Stored<Any>).set(value)

    /** Reads the pages the way the settings and their search do. */
    private class Probe(private val pages: List<SearchableSettings>) : Screen() {
        @Transient val rows = mutableMapOf<SearchableSettings, List<Preference>>()

        /** The line below the title, as a row draws it. */
        @Transient val below = mutableMapOf<PreferenceItem<*, *>, String?>()

        @Composable
        override fun Content() = pages.forEach { page ->
            val read = page.getPreferences()
            val lines = read.flatMap { if (it is Preference.PreferenceGroup) it.preferenceItems else listOf(it as PreferenceItem<*, *>) }
                .associateWith { row ->
                    when (row) {
                        is PreferenceItem.ListPreference<*> -> row.internalSubtitleProvider(row.preference.get(), row.entries)
                        is PreferenceItem.MultiSelectListPreference -> row.subtitleProvider(row.preference.get(), row.entries)
                        else -> row.subtitle?.toString()
                    }
                }
            SideEffect {
                rows[page] = read
                below += lines
            }
        }
    }
}
