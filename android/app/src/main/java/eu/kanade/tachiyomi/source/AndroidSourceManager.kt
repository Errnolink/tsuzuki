@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.source.online.all.MergedSource
import exh.log.xLogD
import exh.log.xLogE
import exh.source.BlacklistedSources
import exh.source.DelegatedHttpSource
import exh.source.EnhancedHttpSource
import exh.source.MERGED_SOURCE_ID
import dev.errnolink.tsuzuki.extension.RegisteredSources
import dev.errnolink.tsuzuki.extension.SourceRegistration
import exh.source.handleSourceLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

class AndroidSourceManager(
    private val context: Context,
    // Tsuzuki: loads every installed extension as it is made, so it is made by the first lookup and never by the first screen
    private val extensionManager: Lazy<ExtensionManager>,
    private val sourceRepository: StubSourceRepository,
) : SourceManager {

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val downloadManager: DownloadManager by injectLazy()

    private val scope = CoroutineScope(Job() + Dispatchers.IO)

    private val sourcesMapFlow = MutableStateFlow(RegisteredSources())

    // Tsuzuki -->
    private val listing = Any()
    private var isListing = false

    /**
     * What a lookup reads. One that comes before the sources are listed lists them itself: a title page asks once, so an
     * empty answer would tell it that its source is missing for as long as it is open.
     */
    private val registeredSources: RegisteredSources
        get() {
            if (!_isInitialized.value) {
                val registration = extensionManager.value.currentRegistration()
                synchronized(listing) {
                    // Not when the background was faster, nor when a source asks for another while it is being listed
                    if (!_isInitialized.value && !isListing) listSources(registration)
                }
            }
            return sourcesMapFlow.value
        }

    private fun listSources(registration: SourceRegistration) = synchronized(listing) {
        isListing = true
        try {
            val sources = mutableMapOf<Long, Source>(
                LocalSource.ID to LocalSource(
                    context,
                    Injekt.get(),
                    Injekt.get(),
                    sourcePreferences.allowLocalSourceHiddenFolders()::get,
                ),
                MERGED_SOURCE_ID to MergedSource(),
            )
            sourcesMapFlow.value = registration.register(
                sources,
                internalize = { source ->
                    // Delegating a source builds the app's version of it, which reads the extension (its client,
                    // its headers). A failure there, such as an Error (TODO(), a class missing from the app),
                    // crashed the app on every start: keep the extension's own source.
                    val internal = try {
                        source.toInternalSource()
                    } catch (e: Throwable) {
                        this@AndroidSourceManager.xLogE("Failed to delegate source ${source.name} (${source.id})", e)
                        source
                    }
                    internal.also { registerStubSource(StubSource.from(it)) }
                },
                builtIn = { id, exh, lang -> EHentai(id, exh, context, lang) },
            )
            _isInitialized.value = true
        } finally {
            isListing = false
        }
    }
    // Tsuzuki <--

    private val stubSourcesMap = ConcurrentHashMap<Long, StubSource>()

    override val sources: Flow<List<Source>> = sourcesMapFlow.map { it.values.toList() }

    // SY -->
    private val sourcePreferences: SourcePreferences by injectLazy()
    // SY <--
    // KMK -->
    private val getMergedReferencesById: GetMergedReferencesById by injectLazy()
    // KMK <--

    init {
        scope.launch {
            extensionManager.value.sourceRegistrations.collectLatest(::listSources)
        }
        scope.launch {
            sourceRepository.subscribeAll()
                .collectLatest { sources ->
                    sources.forEach {
                        stubSourcesMap[it.id] = it
                    }
                }
        }
    }

    private fun Source.toInternalSource(): Source {
        // EXH -->
        val sourceQName = this::class.qualifiedName
        val delegate = if (sourceQName != null) {
            DELEGATED_SOURCES.firstOrNull { delegated ->
                sourceQName == delegated.originalSourceQualifiedClassName ||
                    (delegated.factory && sourceQName.startsWith(delegated.originalSourceQualifiedClassName))
            }
        } else {
            null
        }
        return if (this is HttpSource && delegate != null) {
            xLogD("Delegating source: %s -> %s!", sourceQName, delegate.newSourceClass.qualifiedName)
            val enhancedSource = EnhancedHttpSource(
                this,
                delegate.newSourceClass.constructors.find { it.parameters.size == 2 }!!.call(this, context),
            )

            currentDelegatedSources[enhancedSource.originalSource.id] = DelegatedSource(
                enhancedSource.originalSource.name,
                enhancedSource.originalSource.id,
                enhancedSource.originalSource::class.qualifiedName ?: delegate.originalSourceQualifiedClassName,
                (enhancedSource.enhancedSource as DelegatedHttpSource)::class,
                delegate.factory,
            )
            enhancedSource
        } else {
            this
        }
        // EXH <--
    }

    override fun get(sourceKey: Long): Source? {
        return registeredSources[sourceKey]
    }

    override fun getOrStub(sourceKey: Long): Source {
        return registeredSources[sourceKey] ?: stubSourcesMap.getOrPut(sourceKey) {
            runBlocking { createStubSource(sourceKey) }
        }
    }

    override fun getAll() = registeredSources.values.toList()

    override fun getOnlineSources() = registeredSources.values.filterIsInstance<HttpSource>()

    override fun getStubSources(): List<StubSource> {
        val registered = registeredSources
        return stubSourcesMap.values.filterNot { it.id in registered }
    }

    // SY -->
    override fun getVisibleOnlineSources() = registeredSources.values
        .filterIsInstance<HttpSource>()
        .filter {
            it.id !in BlacklistedSources.HIDDEN_SOURCES
        }

    override fun getVisibleSources() = registeredSources.values
        .filter {
            it.id !in BlacklistedSources.HIDDEN_SOURCES
        }

    fun getDelegatedSources() = registeredSources.values
        .filterIsInstance<EnhancedHttpSource>()
        .mapNotNull { enhancedHttpSource ->
            enhancedHttpSource.enhancedSource as? DelegatedHttpSource
        }
    // SY <--

    // KMK -->
    override suspend fun getMergedSources(mangaId: Long): List<Source> {
        val sources = getMergedReferencesById.await(mangaId)
        return sources.distinctBy { it.mangaSourceId }
            .map { getOrStub(it.mangaSourceId) }
    }
    // KMK <--

    private fun registerStubSource(source: StubSource) {
        scope.launch {
            val dbSource = sourceRepository.getStubSource(source.id)
            if (dbSource == source) return@launch
            sourceRepository.upsertStubSource(source.id, source.lang, source.name)
            if (dbSource != null) {
                downloadManager.renameSource(dbSource, source)
            }
        }
    }

    private suspend fun createStubSource(id: Long): StubSource {
        sourceRepository.getStubSource(id)?.let {
            return it
        }
        extensionManager.value.getSourceData(id)?.let {
            registerStubSource(it)
            return it
        }
        return StubSource(id = id, lang = "", name = "")
    }

    // SY -->
    companion object {
        private const val fillInSourceId = Long.MAX_VALUE

        /*
         * If an extension is declaring sub-classes based on the main class, then set `factory=true` and
         * only put the package without the class name. For example:
         * "eu.kanade.tachiyomi.extension.all.mangadex" instead of "eu.kanade.tachiyomi.extension.all.mangadex.MangaDex"
         */
        val DELEGATED_SOURCES = listOf(
            DelegatedSource(
                "MangaDex",
                fillInSourceId,
                "eu.kanade.tachiyomi.extension.all.mangadex.MangaDex",
                MangaDex::class,
            ),
        )

        val currentDelegatedSources: MutableMap<Long, DelegatedSource> =
            ListenMutableMap(mutableMapOf(), ::handleSourceLibrary)

        data class DelegatedSource(
            val sourceName: String,
            val sourceId: Long,
            val originalSourceQualifiedClassName: String,
            val newSourceClass: KClass<out DelegatedHttpSource>,
            val factory: Boolean = false,
        )
    }

    private class ListenMutableMap<K, V>(
        private val internalMap: MutableMap<K, V>,
        private val listener: () -> Unit,
    ) : MutableMap<K, V> by internalMap {
        override fun clear() {
            val clearResult = internalMap.clear()
            listener()
            return clearResult
        }

        override fun put(key: K, value: V): V? {
            val putResult = internalMap.put(key, value)
            if (putResult == null) {
                listener()
            }
            return putResult
        }

        override fun putAll(from: Map<out K, V>) {
            internalMap.putAll(from)
            listener()
        }

        override fun remove(key: K): V? {
            val removeResult = internalMap.remove(key)
            if (removeResult != null) {
                listener()
            }
            return removeResult
        }
    }

    // SY <--
}
