package dev.errnolink.tsuzuki.widget

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

enum class WidgetBackground { Opaque, Half, Transparent }

/** A chapter is new for this widget when it arrived at or after [since]. */
data class PinnedTitle(val mangaId: Long, val since: Long)

data class NewChapterWidgetConfig(val background: WidgetBackground, val titles: List<PinnedTitle>)

/** What each placed widget shows, by the launcher's widget id. Those ids mean nothing on another phone, so backups leave this out. */
class NewChapterWidgetStore(preferenceStore: PreferenceStore) {
    private val saved = preferenceStore.getStringSet(Preference.appStateKey("new_chapter_widgets"))

    fun all(): Map<Int, NewChapterWidgetConfig> = decode(saved.get())

    fun changes(): Flow<Map<Int, NewChapterWidgetConfig>> = saved.changes().map(::decode)

    operator fun get(widgetId: Int): NewChapterWidgetConfig? = all()[widgetId]

    /** A title that was pinned already keeps its start, so a change of the widget never hides a waiting chapter. */
    fun save(widgetId: Int, background: WidgetBackground, mangaIds: Collection<Long>, now: Long = System.currentTimeMillis()) = edit {
        val before = it[widgetId]?.titles.orEmpty().associateBy(PinnedTitle::mangaId)
        it + (widgetId to NewChapterWidgetConfig(background, mangaIds.distinct().map { id -> before[id] ?: PinnedTitle(id, now) }))
    }

    fun remove(widgetIds: Collection<Int>) = edit { it - widgetIds.toSet() }

    /** Moves any pin for [oldMangaId] to [newMangaId], keeping the earlier start time if both were pinned. */
    fun rewriteMangaId(oldMangaId: Long, newMangaId: Long) {
        if (oldMangaId == newMangaId) return
        synchronized(Lock) {
            val current = all()
            if (current.values.none { config -> config.titles.any { it.mangaId == oldMangaId } }) return
            val updated = current.mapValues { (_, config) ->
                if (config.titles.none { it.mangaId == oldMangaId }) return@mapValues config
                val merged = linkedMapOf<Long, PinnedTitle>()
                for (pin in config.titles) {
                    val targetId = if (pin.mangaId == oldMangaId) newMangaId else pin.mangaId
                    val existing = merged[targetId]
                    merged[targetId] = if (existing == null) {
                        pin.copy(mangaId = targetId)
                    } else {
                        existing.copy(since = minOf(existing.since, pin.since))
                    }
                }
                config.copy(titles = merged.values.toList())
            }
            saved.set(updated.map { (id, config) -> encode(id, config) }.toSet())
        }
    }

    private fun edit(change: (Map<Int, NewChapterWidgetConfig>) -> Map<Int, NewChapterWidgetConfig>) = synchronized(Lock) {
        saved.set(change(all()).map { (id, config) -> encode(id, config) }.toSet())
    }

    private companion object {
        val Lock = Any()

        fun encode(id: Int, config: NewChapterWidgetConfig) =
            "$id|${config.background.name}|${config.titles.joinToString(",") { "${it.mangaId}:${it.since}" }}"

        fun decode(entries: Set<String>): Map<Int, NewChapterWidgetConfig> = entries.mapNotNull { entry ->
            val parts = entry.split('|')
            val id = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            val background = WidgetBackground.entries.find { it.name == parts.getOrNull(1) } ?: WidgetBackground.Opaque
            val titles = parts.getOrNull(2).orEmpty().split(',').mapNotNull { pin ->
                val (mangaId, since) = pin.split(':').map(String::toLongOrNull).takeIf { it.size == 2 } ?: return@mapNotNull null
                PinnedTitle(mangaId ?: return@mapNotNull null, since ?: return@mapNotNull null)
            }
            id to NewChapterWidgetConfig(background, titles)
        }.toMap()
    }
}
