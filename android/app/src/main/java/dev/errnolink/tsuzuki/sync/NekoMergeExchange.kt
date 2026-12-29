package dev.errnolink.tsuzuki.sync

import android.content.Context
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.withoutReading
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.merge.Arrived
import eu.kanade.tachiyomi.data.sync.merge.Known
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * The switch and the names of docs/neko-merge/EXCHANGE.md. While [ENABLED] is false no sync service asks for, sends
 * or stages the native form, and every request, body and restore is what it was before.
 */
object NekoMergeExchange {
    const val ENABLED = true

    /** W2: the capability a partner announces in `caps`, and this phone in `X-Sync-Caps`. */
    const val CAPABILITY = "neko-merge-1"
    const val HEADER_CAPS = "X-Sync-Caps"
    const val HEADER_REQUEST_ID = "X-Sync-Request-ID"
    const val HEADER_FORM = "X-Sync-Form"
    const val HEADER_BASE = "X-Sync-Base"

    /** Whether the switch is on and the cached `caps` of the hub hold the capability. */
    fun asked(cachedCaps: String, switchOn: Boolean = ENABLED): Boolean = switchOn && cachedCaps.split(',').any { it.trim() == CAPABILITY }

    /** The value of `X-Sync-Caps` for a request; null leaves the header out. */
    fun capsHeader(native: Boolean, chapterDelta: Boolean): String? = listOfNotNull(
        "chapter-delta".takeIf { chapterDelta },
        CAPABILITY.takeIf { native },
    ).takeIf { it.isNotEmpty() }?.joinToString(",")

    fun requestId(deviceId: String, snapshotStartedAt: Long): String = "$deviceId:$snapshotStartedAt"

    /**
     * The generation the store holds for a converted title, by owner key; null when the title is not converted.
     * The storage step sets it once the branches meet; until then a title is held at the generation of its record
     * and of the fence file only.
     */
    @Volatile
    internal var convertedGeneration: (OriginKey) -> Long? = { null }
}

/** Why an edit is refused while the paired partner is old. Shown by the interface as it is. */
enum class MergeEditRefusal(val reason: String) {
    PARTNER_OLD(
        "The PC or hub this phone is paired with can't take a change to a merged title yet. " +
            "Update it before attaching, detaching or changing the main source.",
    ),
}

/** One decision point for attaching, detaching and changing the main source of a merged title. */
object MergeEditGate {

    /**
     * Null when the edit may go on. With the switch off every edit may. With it on, a partner that did not announce
     * the capability would draw the title wrongly, so the edit waits for its update. Reading and syncing go on.
     */
    fun refusal(switchOn: Boolean = NekoMergeExchange.ENABLED, cachedCaps: String): MergeEditRefusal? =
        if (switchOn && !NekoMergeExchange.asked(cachedCaps, switchOn)) MergeEditRefusal.PARTNER_OLD else null

    /** Only a paired PC can be too old. A phone alone, a file or a plain server gets the old form, as today. */
    fun refusal(preferences: SyncPreferences, switchOn: Boolean = NekoMergeExchange.ENABLED): MergeEditRefusal? =
        refusal(switchOn && preferences.isPairedHub(), preferences.syncCaps().get())
}

/**
 * The generations this phone holds of merged titles, by owner key, between syncs. An entry with no title means the
 * topology was edited here and is this device's; a lower or equal generation from away does not change it.
 */
internal class MergeFences(private val file: File) {

    @Serializable
    private data class Entry(val g: Long, val t: String? = null)

    private val codec = MapSerializer(String.serializer(), Entry.serializer())
    private val json = Json { encodeDefaults = false }

    /** Without the file, or when it can't be read, nothing is held: every title is then written as it arrives. */
    fun load(): Map<OriginKey, Known> = try {
        if (!file.exists()) {
            emptyMap()
        } else {
            file.readText().let { json.decodeFromString(codec, it) }.mapNotNull { (key, entry) ->
                MergeWire.parseKey(key)?.let { owner ->
                    owner to Known(
                        entry.g,
                        entry.t?.let { runCatching { GraphJson.decodeFromString(GraphTitle.serializer(), it) }.getOrNull() },
                    )
                }
            }.toMap()
        }
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "The merge fences can't be read" }
        emptyMap()
    }

    /**
     * After a sync: the titles it brought. A title edited here while the sync ran is held at a higher generation by then,
     * and that edit stays. Titles the sync did not see keep their entry.
     */
    fun remember(arrived: List<Arrived>) = synchronized(lock) {
        if (arrived.isEmpty()) return@synchronized
        val held = load().toMutableMap()
        arrived.forEach { item ->
            val owner = item.title.owner
            if (item.generation >= (held[owner]?.generation ?: 0L)) held[owner] = Known(item.generation, withoutReading(item.title))
        }
        write(held)
    }

    /** A topology edit made here: the title's generation rises above every one seen, and its topology is this device's. */
    fun bump(owner: OriginKey): Long = synchronized(lock) {
        val held = load().toMutableMap()
        val next = maxOf(held[owner]?.generation ?: 0L, NekoMergeExchange.convertedGeneration(owner) ?: 0L) + 1L
        held[owner] = Known(next, null)
        write(held)
        next
    }

    private fun encode(title: GraphTitle): String = GraphJson.encodeToString(GraphTitle.serializer(), title)

    private fun write(held: Map<OriginKey, Known>) {
        val new = File(file.path + ".new")
        try {
            val entries = held.entries.associate { (key, known) -> MergeWire.keyText(key) to Entry(known.generation, known.title?.let(::encode)) }
            file.parentFile?.mkdirs()
            new.writeText(json.encodeToString(codec, entries))
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "The merge fences can't be kept" }
            new.delete()
        }
    }

    companion object {
        // A sync and an edit each open the file with an object of their own.
        private val lock = Any()

        fun of(context: Context) = MergeFences(File(context.noBackupFilesDir, "merge_fences"))
    }
}
