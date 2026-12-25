package dev.errnolink.tsuzuki.data.library

import eu.kanade.tachiyomi.network.HttpException
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.source.model.SourceNotInstalledException
import java.io.IOException

/** A title in which an update or a sync found [chapters] new chapters. */
data class UpdateFind(val cover: MangaCover, val title: String, val chapters: Int) {
    constructor(manga: Manga, chapters: Int) : this(manga.asMangaCover(), manga.title, chapters)
}

/** Why a title could not be checked, as far as a reader can use it. */
enum class MissReason {
    Offline,
    NotAnswering,
    Refused,
    NotInstalled,
    NoChapters,
    Unreadable,
    ;

    companion object {
        fun of(error: Throwable, online: Boolean): MissReason {
            val causes = generateSequence(error) { it.cause }.take(5).toList()
            val code = causes.firstNotNullOfOrNull { (it as? HttpException)?.code }
            return when {
                causes.any { it is SourceNotInstalledException } -> NotInstalled
                causes.any { it is NoChaptersException } -> NoChapters
                code != null -> if (code in setOf(401, 403, 429, 503)) Refused else if (code >= 500) NotAnswering else Unreadable
                causes.any { it is IOException } -> if (!online) Offline else NotAnswering
                else -> Unreadable
            }
        }

        /** Why a whole run stopped, when its cause is one of the kinds above; null when it is none of them, so that nothing is claimed. */
        fun ofRun(error: Throwable, online: Boolean): MissReason? {
            val known = generateSequence(error) { it.cause }.take(5).any {
                it is IOException || it is HttpException || it is NoChaptersException || it is SourceNotInstalledException
            }
            return if (known) of(error, online) else null
        }
    }
}

/** A title that an update could not check. */
data class UpdateMiss(val cover: MangaCover, val title: String, val source: String, val reason: MissReason) {
    constructor(manga: Manga, source: String, reason: MissReason) : this(manga.asMangaCover(), manga.title, source, reason)
}

/** The titles that hold more chapters than [before], or were not there: what a sync brought. */
internal fun broughtTitles(before: Map<Long, Long>, after: List<Pair<Manga, Long>>): List<UpdateFind> = after.mapNotNull { (manga, chapters) ->
    val more = chapters - (before[manga.id] ?: 0L)
    if (more > 0) UpdateFind(manga, more.toInt()) else null
}
