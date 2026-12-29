package dev.errnolink.tsuzuki.backup.kotatsu

import android.content.Context
import android.net.Uri
import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper.SourceIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.utils.MdUtil
import exh.source.getMainSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object KotatsuRestoreSupport {

    /** Whether the picked file is a Kotatsu backup zip (by content). */
    fun isKotatsuBackup(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { KotatsuBackupReader.isKotatsuBackup(it) } ?: false
    }.getOrDefault(false)

    /**
     * Converts a Kotatsu backup uri into the app's [eu.kanade.tachiyomi.data.backup.models.Backup]
     * model without network requests. `resolveProgress = false` skips local chapter lookups (the
     * restore screen only needs sources and counts); `requireSources = false`
     * answers before the source manager finished loading (validation only —
     * installed sources seen then are matched, the rest count as unmatched).
     */
    suspend fun convert(
        context: Context,
        uri: Uri,
        resolveProgress: Boolean = true,
        requireSources: Boolean = true,
    ): KotatsuConversion {
        val backup = context.contentResolver.openInputStream(uri)?.use { KotatsuBackupReader.read(it) }
            ?: throw IllegalStateException("Kotatsu backup could not be read")

        val sourceManager: SourceManager = Injekt.get()
        if (requireSources) sourceManager.isInitialized.first { it }
        val sources = sourceManager.getAll()
            .distinctBy { it.id }
            .map { SourceIdentity(it.id, it.name, it.lang, (it as? HttpSource)?.baseUrl) }

        val mangaDex = mangaDexIdentity(sourceManager)

        val converter = KotatsuBackupConverter(
            sources = sources,
            mangaDex = mangaDex,
            resolveChapters = if (resolveProgress) {
                ::storedChapters
            } else {
                { _, _, _ -> emptyList() }
            },
        )
        return converter.convert(backup)
    }

    /** The app's own MangaDex source identity, resolved at runtime — never a literal id. */
    private fun mangaDexIdentity(sourceManager: SourceManager): SourceIdentity? {
        val enabled = MdUtil.getEnabledMangaDex(sourceManager = sourceManager)
        val mangaDex = enabled
            ?: sourceManager.getOnlineSources()
                .asSequence()
                .mapNotNull { it.getMainSource<MangaDex>() }
                .firstOrNull()
        return mangaDex?.let { SourceIdentity(it.id, it.name, it.lang, it.baseUrl) }
    }

    private suspend fun storedChapters(
        manga: KotatsuManga,
        sourceId: Long,
        url: String,
    ): List<KotatsuChapter>? {
        val existing = Injekt.get<GetMangaByUrlAndSourceId>().await(url, sourceId)
        if (existing != null) {
            val chapters = Injekt.get<GetChaptersByMangaId>().await(existing.id)
            if (chapters.isNotEmpty()) {
                return chapters.sortedBy { it.sourceOrder }.map {
                    KotatsuChapter(
                        url = it.url,
                        name = it.name,
                        chapterNumber = ChapterRecognition.parseChapterNumber(manga.title, it.name, it.chapterNumber),
                        scanlator = it.scanlator,
                        dateUpload = it.dateUpload,
                    )
                }
            }
        }

        return null
    }

    /** Each title already has a durable pending memo. A failed or stopped refresh leaves it for next time. */
    internal suspend fun fetchChapters(titles: List<BackupManga>, onUnavailable: (String) -> Unit) {
        if (titles.isEmpty()) return
        val getTitle = Injekt.get<GetMangaByUrlAndSourceId>()
        val update = Injekt.get<UpdateMangaFromRemote>()
        val sources = Injekt.get<SourceManager>()
        for (record in titles) {
            currentCoroutineContext().ensureActive()
            val title = getTitle.await(record.url, record.source) ?: continue
            if (KotatsuProgress.read(title.memo[KotatsuProgress.KEY])?.pending != true) continue
            val fetched = try {
                withTimeoutOrNull(15_000) {
                    val source = sources.get(record.source) ?: return@withTimeoutOrNull false
                    update(source, title, fetchChapters = true).getOrThrow()
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // An extension may fail with a linkage error as well as a network exception.
                false
            }
            if (fetched != true) onUnavailable("${record.title}: chapter list unavailable. Refresh the title to recover its history.")
        }
    }
}
