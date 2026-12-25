package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.system.AppExit
import dev.errnolink.tsuzuki.system.ExitKind
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Why the app ended last time: the row beside the crash log, and the list behind it. */
class RenderExitHistoryTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)
    private val row = "When the app closed by itself"
    private val stored get() = Injekt.get<PreferenceStore>().getString(Preference.appStateKey("exit_history"), "")

    @Before fun lend() = lendPhoneParts()

    @After fun takeBack() = takePhonePartsBack()

    @Test
    fun exitHistory() = render(
        listOf(
            Scene("exit-none", looks) { open(emptyList()) },
            Scene("exit-row", looks, undo = ::undo) { open(exits) },
            Scene("exit-list", looks, undo = ::undo) { open(exits).apply { check(tap(row)); settle(45) } },
        ),
    )

    private val exits = listOf(ExitKind.Memory to true, ExitKind.Crash to true, ExitKind.Memory to false, ExitKind.Frozen to true, ExitKind.System to false)
        .mapIndexed { index, (kind, onScreen) -> AppExit(1_766_500_000_000 - index * 93_600_000L, kind, onScreen) }

    private fun open(exits: List<AppExit>): Window {
        stored.set(Json.encodeToString(exits))
        return settings().apply {
            // Below the fold of a phone on its side.
            check(reveal("Advanced") && tap("Advanced", opensScreen = true)) { "Advanced does not open" }
            settle(20)
            check(reveal(row)) { "No row $row" }
            settle(20)
        }
    }

    private fun undo() = stored.delete()
}
