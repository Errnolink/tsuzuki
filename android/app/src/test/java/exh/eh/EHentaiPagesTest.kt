package exh.eh

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.pref.DelegateSourcePreferences
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File

/** Pages the real parser reads, with the network answered from memory. */
class EHentaiPagesTest {
    private val previous = Injekt
    @TempDir
    lateinit var folder: File
    private var page: (String) -> String = { "" }
    private val requests = mutableListOf<String>()
    private lateinit var source: EHentai

    @BeforeEach
    fun setUp() {
        val network = mockk<NetworkHelper>()
        every { network.delegateSourcePreferences } returns DelegateSourcePreferences(InMemoryPreferenceStore())
        every { network.client } returns OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(page(url).toResponseBody()).build()
        }.build()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(mockk<Application>(relaxed = true) { every { cacheDir } returns folder })
        Injekt.addSingleton(NetworkPreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(network)
        Injekt.addSingleton(DelegateSourcePreferences(InMemoryPreferenceStore()))
        Injekt.addSingleton(ExhPreferences(InMemoryPreferenceStore()))
        source = EHentai(EXH_SOURCE_ID, true, mockk<Context>())
    }

    @AfterEach
    fun tearDown() {
        Injekt = previous
    }

    @Test
    fun `an empty answer from expired cookies is not an empty favorites list`() {
        assertThrows<EHentai.NotLoggedInException> { runBlocking { source.fetchFavorites() } }
        page = { "<html><body>This page requires you to log on.</body></html>" }
        assertThrows<EHentai.NotLoggedInException> { runBlocking { source.fetchFavorites() } }
    }

    @Test
    fun `an account with no favorites still syncs`() {
        page = {
            "<html><body><div class=\"nosel\">" +
                (0..9).joinToString("") { "<div class=\"fp\"><div>0</div><div></div><div>Favorites $it</div></div>" } +
                "<div class=\"fp fps\">Show All Favorites</div></div></body></html>"
        }
        val (favorites, names) = runBlocking { source.fetchFavorites() }
        assertEquals(0, favorites.size)
        assertEquals(List(10) { "Favorites $it" }, names)
    }

    @Test
    fun `a gallery with thousands of thumbnail pages lists every page in order`() {
        val last = 4_000
        page = { url ->
            val index = url.substringAfter("?p=", "0").toInt()
            val next = if (index < last) "<a onclick=\"return false\" href=\"https://exhentai.org/g/1/a/?p=${index + 1}\">></a>" else ""
            "<div id=\"gdt\"><a href=\"/s/${index + 1}\"><div title=\"Page ${index + 1}: a.jpg\"></div></a></div>$next"
        }
        val chapter = SChapter.create().apply { url = "/g/1/a/" }
        @Suppress("DEPRECATION")
        val pages = source.fetchPageList(chapter).toBlocking().single()
        assertEquals(last + 1, requests.size)
        assertEquals((0..last).map { it to "/s/${it + 1}" }, pages.map { it.index to it.url })
    }
}
