package dev.errnolink.tsuzuki.ehentai

import android.app.Application
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.favorites.FakeEhSite
import exh.pref.DelegateSourcePreferences
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** The real source in front of a site that answers from memory. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
abstract class EhSourceTest {
    private val previous = Injekt
    internal val site = FakeEhSite()
    internal open val http get() = site.client
    internal val interval = TestPreference(0)
    internal val loggedIn = TestPreference(true)
    internal val originals = TestPreference(false)
    internal val searchWatched = TestPreference(false)
    internal val dataSaver = TestPreference(SourcePreferences.DataSaver.NONE)
    internal lateinit var source: EHentai

    @Before
    fun setUpSource() {
        clearTraffic()
        val exhPreferences = spyk(ExhPreferences(InMemoryPreferenceStore())) {
            every { ehRequestInterval() } returns interval
            every { enableExhentai() } returns loggedIn
            every { ehLoadOriginals() } returns originals
            every { passHashVal() } returns TestPreference("secret")
            every { ehSearchWatchedTags() } returns searchWatched
        }
        val network = mockk<NetworkHelper>()
        every { network.delegateSourcePreferences } returns DelegateSourcePreferences(InMemoryPreferenceStore())
        every { network.client } returns http
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<Application>(RuntimeEnvironment.getApplication())
        Injekt.addSingleton(NetworkPreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(network)
        Injekt.addSingleton(DelegateSourcePreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(exhPreferences)
        Injekt.addSingleton(spyk(SourcePreferences(InMemoryPreferenceStore())) {
            every { dataSaver() } returns dataSaver
            every { dataSaverExcludedSources() } returns TestPreference(emptySet())
        })
        source = newSource()
    }

    @After
    fun tearDownSource() {
        Injekt = previous
        clearTraffic()
    }

    /** As after a restart: nothing in memory is left. */
    internal fun newSource() = EHentai(EXH_SOURCE_ID, true, RuntimeEnvironment.getApplication())

    private fun clearTraffic() = EhStop.entries.forEach(EhTraffic.shared::resume)

    internal val asked get() = site.seen.map { it.request.url.toString() }

    /** Virtual time, and no answer may stay open. */
    internal fun check(block: suspend TestScope.() -> Unit) = runTest {
        block()
        assertEquals("answers left open", 0, site.open.get())
    }

    internal fun answer(block: FakeEhSite.Visit.(url: String) -> Response) {
        site.answer = { block(request.url.toString()) }
    }
}
