package eu.kanade.tachiyomi.data.coil

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import coil3.Extras
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Size
import eu.kanade.tachiyomi.data.cache.CoverCache
import exh.md.utils.MangaDexCoverQuality
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class ThreadGuardedSharedPreferences(
    private val delegate: SharedPreferences,
    private val forbiddenThread: () -> Thread,
    val readsOnForbiddenThread: AtomicInteger = AtomicInteger(0),
) : SharedPreferences by delegate {
    private fun recordRead() {
        if (Thread.currentThread() === forbiddenThread()) {
            readsOnForbiddenThread.incrementAndGet()
        }
    }

    override fun getInt(key: String?, defValue: Int): Int {
        recordRead()
        return delegate.getInt(key, defValue)
    }

    override fun getString(key: String?, defValue: String?): String? {
        recordRead()
        return delegate.getString(key, defValue)
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        recordRead()
        return delegate.getBoolean(key, defValue)
    }

    /** Open once somebody follows these preferences. */
    val followed = CountDownLatch(1)

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        delegate.registerOnSharedPreferenceChangeListener(listener)
        followed.countDown()
    }

    override fun getAll(): MutableMap<String, *> {
        recordRead()
        return delegate.all
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MangaCoverKeyerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val previousInjekt = Injekt
    private lateinit var app: Application
    private lateinit var rawPrefs: SharedPreferences
    private lateinit var guardedPrefs: ThreadGuardedSharedPreferences
    private lateinit var coverCache: CoverCache

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val mainThread = Thread.currentThread()
        rawPrefs = app.getSharedPreferences("cover_keyer_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        guardedPrefs = ThreadGuardedSharedPreferences(rawPrefs, forbiddenThread = { mainThread })
        coverCache = CoverCache(app)
        coverCache.deleteCustomCover(42L)
        coverCache.deleteCustomCover(101L)
        coverCache.deleteCustomCover(102L)
        MangaCoverFetcher.resetCoverQualityForTest()

        // A scope keeps the first singleton it gets, which would be the preferences of an earlier test
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<PreferenceStore>(AndroidPreferenceStore(app, guardedPrefs))
        Injekt.addSingleton<CoverCache>(coverCache)
        Injekt.addSingletonFactory {
            GetCustomMangaInfo(
                object : tachiyomi.domain.manga.repository.CustomMangaRepository {
                    override fun get(mangaId: Long) = null
                    override fun set(mangaInfo: tachiyomi.domain.manga.model.CustomMangaInfo) = Unit
                },
            )
        }
    }

    @After
    fun tearDown() {
        MangaCoverFetcher.resetCoverQualityForTest()
        Injekt = previousInjekt
        coverCache.deleteCustomCover(42L)
        coverCache.deleteCustomCover(101L)
        coverCache.deleteCustomCover(102L)
    }

    private fun testManga(
        id: Long,
        url: String? = "https://example.com/covers/$id.jpg",
        lastModified: Long = 1_000L,
        favorite: Boolean = true,
    ): Manga = Manga.create().copy(
        id = id,
        source = 1L,
        url = "/manga/$id",
        ogTitle = "Title $id",
        ogThumbnailUrl = url,
        favorite = favorite,
        coverLastModified = lastModified,
    )

    private fun options(
        size: Size = Size(300, 450),
        useCustomCover: Boolean = true,
    ): Options = Options(
        context = app,
        size = size,
        extras = Extras.Builder()
            .set(MangaCoverFetcher.USE_CUSTOM_COVER_KEY, useCustomCover)
            .build(),
    )

    @Test
    fun settingChangingAndRemovingCustomCoverChangesKeyImmediately() {
        val manga = testManga(id = 42L, lastModified = 1_000L)
        val cover = manga.asMangaCover()
        val coverKeyer = MangaCoverKeyer(coverCache)
        val mangaKeyer = MangaKeyer(coverCache)
        val opts = options()

        val initialCoverKey = coverKeyer.key(cover, opts)
        val initialMangaKey = mangaKeyer.key(manga, opts)
        assertEquals(initialCoverKey, initialMangaKey)

        // Set custom cover #1 (same lastModified).
        coverCache.setCustomCoverToCache(manga, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
        val firstCustomCoverKey = coverKeyer.key(cover, opts)
        val firstCustomMangaKey = mangaKeyer.key(manga, opts)
        assertEquals(firstCustomCoverKey, firstCustomMangaKey)
        assertNotEquals("Setting a custom cover must change the cover key", initialCoverKey, firstCustomCoverKey)

        // Replace custom cover with #2 while lastModified is unchanged: key MUST change so Coil does not serve stale pixels.
        coverCache.setCustomCoverToCache(manga, ByteArrayInputStream(byteArrayOf(4, 5, 6, 7)))
        val secondCustomCoverKey = coverKeyer.key(cover, opts)
        val secondCustomMangaKey = mangaKeyer.key(manga, opts)
        assertEquals(secondCustomCoverKey, secondCustomMangaKey)
        assertNotEquals(
            "Replacing a custom cover must change the key even when lastModified is unchanged",
            firstCustomCoverKey,
            secondCustomCoverKey,
        )

        // Remove custom cover while lastModified is unchanged: key MUST change to a distinct key.
        assertTrue(coverCache.deleteCustomCover(manga.id))
        val afterRemoveCoverKey = coverKeyer.key(cover, opts)
        val afterRemoveMangaKey = mangaKeyer.key(manga, opts)
        assertEquals(afterRemoveCoverKey, afterRemoveMangaKey)
        assertNotEquals("Removing a custom cover must change the key", secondCustomCoverKey, afterRemoveCoverKey)
        assertNotEquals("Removed custom cover must not collide with the first custom cover key", firstCustomCoverKey, afterRemoveCoverKey)
    }

    @Test
    fun removingPreExistingCustomCoverFromPriorSessionChangesKeyImmediately() {
        val manga = testManga(id = 42L, lastModified = 2_000L)
        // Simulate a custom cover left on disk from an earlier app process before CoverCache was created.
        val preExistingFile = coverCache.getCustomCoverFile(manga.id)
        preExistingFile.parentFile?.mkdirs()
        preExistingFile.writeBytes(byteArrayOf(9, 8, 7))

        val freshCache = CoverCache(app)
        val coverKeyer = MangaCoverKeyer(freshCache)
        val cover = manga.asMangaCover()
        val opts = options()

        val keyWithPreExistingCustom = coverKeyer.key(cover, opts)
        assertTrue(freshCache.deleteCustomCover(manga.id))
        val keyAfterDelete = coverKeyer.key(cover, opts)

        assertNotEquals(
            "Deleting a pre-existing custom cover must change the key immediately",
            keyWithPreExistingCustom,
            keyAfterDelete,
        )
    }

    @Test
    fun deleteFromCacheWithCustomCoverBumpsKey() {
        val manga = testManga(id = 42L, lastModified = 2_500L)
        coverCache.setCustomCoverToCache(manga, ByteArrayInputStream(byteArrayOf(5, 6, 7)))
        val keyer = MangaCoverKeyer(coverCache)
        val keyBefore = keyer.key(manga.asMangaCover(), options())

        val deleted = coverCache.deleteFromCache(manga, deleteCustomCover = true)
        assertTrue(deleted >= 1)
        val keyAfter = keyer.key(manga.asMangaCover(), options())
        assertNotEquals(keyBefore, keyAfter)
    }

    @Test
    fun keysDoNotMixUpCoversAcrossMangaIdsOrCustomCoverOption() {
        val sharedUrl = "https://example.com/covers/shared.jpg"
        val mangaWithCustom = testManga(id = 101L, url = sharedUrl, lastModified = 5_000L)
        val mangaWithoutCustom = testManga(id = 102L, url = sharedUrl, lastModified = 5_000L)

        // Pre-existing custom cover on disk for manga 101 from a prior session.
        val file101 = coverCache.getCustomCoverFile(mangaWithCustom.id)
        file101.parentFile?.mkdirs()
        file101.writeBytes(byteArrayOf(11, 22, 33))

        val freshCache = CoverCache(app)
        val coverKeyer = MangaCoverKeyer(freshCache)

        val key101CustomAllowed = coverKeyer.key(mangaWithCustom.asMangaCover(), options(useCustomCover = true))
        val key102CustomAllowed = coverKeyer.key(mangaWithoutCustom.asMangaCover(), options(useCustomCover = true))
        val key101CustomDisabled = coverKeyer.key(mangaWithCustom.asMangaCover(), options(useCustomCover = false))

        assertNotEquals(
            "Manga with a pre-existing custom cover and another manga sharing its URL must not collide",
            key101CustomAllowed,
            key102CustomAllowed,
        )
        assertNotEquals(
            "USE_CUSTOM_COVER_KEY=false must not collide with USE_CUSTOM_COVER_KEY=true",
            key101CustomAllowed,
            key101CustomDisabled,
        )
    }

    @Test
    fun buildingCoverKeyDoesNotHashOrCheckDiskOrReadSharedPreferencesOnCallerThread() {
        val spyCache = spyk(coverCache)
        val coverKeyer = MangaCoverKeyer(spyCache)
        val mangaKeyer = MangaKeyer(spyCache)

        val mdUrl = "https://uploads.mangadex.org/covers/11111111-1111-1111-1111-111111111111/cover.jpg"
        val manga = testManga(id = 42L, url = mdUrl, lastModified = 3_000L)
        val cover = manga.asMangaCover()
        val opts = options(size = Size(300, 450))

        guardedPrefs.readsOnForbiddenThread.set(0)

        val key1 = coverKeyer.key(cover, opts)
        val key2 = mangaKeyer.key(manga, opts)

        assertEquals(key1, key2)
        verify(exactly = 0) { spyCache.getCustomCoverFile(any()) }
        verify(exactly = 0) { spyCache.getCoverFile(any()) }
        assertEquals(
            "Building a cover key must not read SharedPreferences on the caller's thread",
            0,
            guardedPrefs.readsOnForbiddenThread.get(),
        )
    }

    @Test
    fun coverQualityPreferenceChangeUpdatesEffectiveUrlAndKeyOffMainThread() {
        val pref = AndroidPreferenceStore(app, guardedPrefs).getInt("mangadex_cover_quality", MangaDexCoverQuality.AUTOMATIC.value)
        MangaCoverFetcher.MangaCoverFactory(lazy { error("no network") })
        val mdUrl = "https://uploads.mangadex.org/covers/11111111-1111-1111-1111-111111111111/cover.jpg"
        val manga = testManga(id = 42L, url = mdUrl, lastModified = 3_000L)
        val opts = options(size = Size(300, 450))
        val keyer = MangaCoverKeyer(coverCache)

        guardedPrefs.readsOnForbiddenThread.set(0)
        val autoKey = keyer.key(manga.asMangaCover(), opts)
        assertTrue("Expected medium (.512.jpg) variant under AUTOMATIC at 300px, got $autoKey", autoKey.contains(".512.jpg"))
        assertEquals(0, guardedPrefs.readsOnForbiddenThread.get())

        // Following a preference reads it first and listens after that, so a change in between is not heard.
        assertTrue(guardedPrefs.followed.await(5, TimeUnit.SECONDS))
        pref.set(MangaDexCoverQuality.HD_EVERYWHERE.value)
        val deadline = System.currentTimeMillis() + 5_000L
        while (MangaCoverFetcher.currentCoverQuality() != MangaDexCoverQuality.HD_EVERYWHERE && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(MangaDexCoverQuality.HD_EVERYWHERE, MangaCoverFetcher.currentCoverQuality())

        guardedPrefs.readsOnForbiddenThread.set(0)
        val hdKey = keyer.key(manga.asMangaCover(), opts)
        assertNotEquals("Changing cover quality preference must change the key", autoKey, hdKey)
        assertTrue("Expected original cover URL under HD_EVERYWHERE, got $hdKey", !hdKey.contains(".512.jpg") && !hdKey.contains(".256.jpg"))
        assertEquals(0, guardedPrefs.readsOnForbiddenThread.get())
    }

    /** Fetches with a disk cache that only holds [savedKey]. There is no network, so any other key fails. */
    private fun fetchSaved(savedKey: String, manga: Manga) {
        val network = lazy<okhttp3.Call.Factory> { error("no network") }
        val diskCache = DiskCache.Builder().directory(folder.newFolder().toOkioPath()).maxSizeBytes(1_000_000).build()
        val loader = ImageLoader.Builder(app)
            .components {
                add(MangaCoverKeyer(coverCache))
                add(MangaKeyer(coverCache))
            }
            .diskCache(diskCache)
            .build()
        val editor = diskCache.openEditor(savedKey)!!
        diskCache.fileSystem.write(editor.data) { writeUtf8("cover") }
        editor.commit()

        val fetchers = listOf(
            MangaCoverFetcher.MangaCoverFactory(network).create(manga.asMangaCover(), options(), loader),
            MangaCoverFetcher.MangaFactory(network).create(manga, options(), loader),
        )
        for (fetcher in fetchers) {
            val result = runBlocking { fetcher.fetch() } as SourceFetchResult
            assertEquals(DataSource.DISK, result.dataSource)
            assertEquals("cover", result.source.use { it.source().readUtf8() })
        }
        diskCache.shutdown()
    }

    @Test
    fun aCoverSavedByAnEarlierVersionIsStillFound() {
        val mdUrl = "https://uploads.mangadex.org/covers/11111111-1111-1111-1111-111111111111/cover.jpg"
        fetchSaved("$mdUrl.512.jpg;3000", testManga(id = 42L, url = mdUrl, lastModified = 3_000L, favorite = false))
    }

    @Test
    fun titlesWithTheSameCoverAddressShareItsFile() {
        val url = "https://example.com/covers/shared.jpg"
        listOf(101L, 102L).forEach { id ->
            fetchSaved("$url;5000", testManga(id = id, url = url, lastModified = 5_000L, favorite = false))
        }
    }

    @Test
    fun theFirstCoverAfterLaunchFollowsTheSavedQuality() {
        rawPrefs.edit().putInt("mangadex_cover_quality", MangaDexCoverQuality.HD_EVERYWHERE.value).commit()
        val mdUrl = "https://uploads.mangadex.org/covers/11111111-1111-1111-1111-111111111111/cover.jpg"

        MangaCoverFetcher.MangaCoverFactory(lazy { error("no network") })

        assertEquals(mdUrl, MangaCoverFetcher.getEffectiveUrl(mdUrl, options(size = Size(300, 450))))
    }
}
