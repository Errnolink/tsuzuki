package dev.errnolink.tsuzuki.extension

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.BlacklistedSources
import exh.source.EHENTAI_EXT_SOURCES
import exh.source.EH_PACKAGE
import exh.source.EH_SOURCE_ID
import exh.source.EXHENTAI_EXT_SOURCES
import exh.source.EXH_SOURCE_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.StubSource

class EhSourceRegistrationTest {
    private val eh = GallerySource("E-Hentai", "e-hentai.org")
    private val ex = GallerySource("ExHentai", "exhentai.org")

    @Test
    fun `Portuguese extension keys never replace the other site's library source`() {
        val portugueseEh = GallerySource("E-Hentai", "e-hentai.org", "pt")
        val portugueseEx = GallerySource("ExHentai", "exhentai.org", "pt")
        assertEquals("pt-BR", EHENTAI_EXT_SOURCES[portugueseEh.id])
        assertEquals("pt-BR", EXHENTAI_EXT_SOURCES[portugueseEx.id])
        assertTrue(EHENTAI_EXT_SOURCES.keys.intersect(EXHENTAI_EXT_SOURCES.keys).isEmpty())
        val sources = registration().resolve()
        assertEquals("E-Hentai", sources[portugueseEh.id]?.name)
        assertEquals("ExHentai", sources[portugueseEx.id]?.name)
    }

    @Test
    fun `trusted package wins for installed languages and uninstall restores the same library IDs`() {
        val installed = installed(eh, ex)
        assertFalse(BlacklistedSources.isBlacklisted(installed, blacklistEnabled = true, isHentaiEnabled = true))
        val sources = registration(installed).resolve()
        assertSame(eh, sources[EH_SOURCE_ID])
        assertSame(ex, sources[EXH_SOURCE_ID])
        assertSame(ex, sources.values.single { it.name == ex.name && it.lang == "all" })
        val englishId = GallerySource("ExHentai", "exhentai.org", "en").id
        assertEquals("en", sources[englishId]?.lang)
        val afterUninstall = registration().resolve()
        assertEquals("E-Hentai", afterUninstall[EH_SOURCE_ID]?.name)
        assertEquals("ExHentai", afterUninstall[EXH_SOURCE_ID]?.name)
    }

    @Test
    fun `a trusted package cannot reintroduce ExHentai through a closed gate`() {
        val extension = installed(eh, ex, GallerySource("ExHentai", "exhentai.org", "en"))
        for (registration in listOf(
            registration(extension, integrated = false),
            registration(extension, loggedIn = false),
            registration(extension, showNsfw = false),
        )) {
            val sources = registration.resolve()
            assertNull(sources[EXH_SOURCE_ID])
            assertTrue(sources.values.none { it.id in EXHENTAI_EXT_SOURCES })
            assertTrue(registration.extensions.single().sources.none { it.id in EXHENTAI_EXT_SOURCES })
        }
        val optedOut = registration(extension, integrated = false)
        assertNull(optedOut.resolve()[EH_SOURCE_ID])
        assertTrue(optedOut.extensions.single().sources.isEmpty())
        assertSame(eh, registration(extension, loggedIn = false).resolve()[EH_SOURCE_ID])
    }

    @Test
    fun `a changed extension key has one browse row but both library IDs resolve`() {
        val replacement = GallerySource("ExHentai", "exhentai.org", versionId = 2)
        val extension = installed(replacement).copy(pkgName = EXH_PACKAGE)
        val sources = registration(extension).resolve()
        assertSame(replacement, sources.values.single { it.name == ex.name && it.lang == "all" })
        assertSame(replacement, sources[replacement.id])
        assertEquals(EXH_SOURCE_ID, sources[EXH_SOURCE_ID]?.id)
        val routes = EhSite.EX.gallerySources(sources.values, listOf(extension), setOf("all"), emptySet())
        assertEquals(replacement.id, routes.single().id)
        val disabled = registration(extension, loggedIn = false).resolve()
        assertNull(disabled[EXH_SOURCE_ID])
        assertNull(disabled[replacement.id])
    }

    @Test
    fun `standalone extension with an unfamiliar key cannot bypass any opt-in`() {
        val source = GallerySource("ExHentai", "exhentai.org", versionId = 2)
        val extension = installed(source).copy(pkgName = EXH_PACKAGE, isNsfw = false)
        assertNull(registration(extension, integrated = false).resolve()[source.id])
        assertNull(registration(extension, loggedIn = false).resolve()[source.id])
        assertNull(registration(extension, showNsfw = false).resolve()[source.id])
    }

    @Test
    fun `a colliding ID from a different host cannot take over the library`() {
        val collision = GallerySource("ExHentai", "example.org")
        val unrelated = GallerySource("Other", "example.org")
        val extension = installed(collision, unrelated).copy(pkgName = "example.other")
        val sources = registration(extension).resolve()
        assertTrue(sources[EXH_SOURCE_ID] is StubSource)
        assertSame(unrelated, sources[unrelated.id])
        assertNull(registration(extension, loggedIn = false).resolve()[EXH_SOURCE_ID])
    }

    @Test
    fun `gallery links select the matching site's enabled source and never fall back across sites`() {
        val english = GallerySource("ExHentai", "exhentai.org", "en")
        val extension = installed(eh, english, ex)
        val active = registration(extension)
        val sources = active.resolve().values
        val enabled = setOf("en", "all")
        val site = requireNotNull(EhSite.forHost("WWW.ExHentai.org"))
        assertEquals(EXH_SOURCE_ID, site.gallerySources(sources, active.extensions, enabled, emptySet()).first().id)
        assertEquals(
            english.id,
            site.gallerySources(sources, active.extensions, enabled, setOf(ex.id.toString())).single().id,
        )
        assertTrue(site.gallerySources(sources, active.extensions, setOf("en"), setOf(english.id.toString())).isEmpty())
        assertNull(EhSite.forHost("exhentai.org.example.org"))
        assertEquals(EhSite.EH, EhSite.forHost("g.e-hentai.org"))
        val closed = registration(extension, loggedIn = false)
        assertTrue(site.gallerySources(closed.resolve().values, closed.extensions, enabled, emptySet()).isEmpty())
    }

    @Test
    fun `plain extension gallery paths retain the built-in library URL and reject unrelated paths`() {
        assertEquals("/g/42/abc123/?nw=always", canonicalGalleryUrl("/g/42/abc123"))
        assertEquals("/g/42/abc123/?nw=always", canonicalGalleryUrl("/g/42/abc123/"))
        assertNull(canonicalGalleryUrl("/g/42/"))
        assertNull(canonicalGalleryUrl("/g/42/abc123/extra"))
        assertNull(canonicalGalleryUrl("/s/abc123/42-1"))
    }

    private fun registration(
        vararg extensions: Extension.Installed,
        integrated: Boolean = true,
        loggedIn: Boolean = true,
        showNsfw: Boolean = true,
    ) = SourceRegistration(extensions.asList(), integrated, loggedIn, showNsfw)

    private fun SourceRegistration.resolve() = register(mutableMapOf(), { it }) { id, exh, lang ->
        StubSource(id, lang, if (exh) "ExHentai" else "E-Hentai")
    }

    private fun installed(vararg sources: Source) = Extension.Installed(
        name = "Gallery",
        pkgName = EH_PACKAGE,
        versionName = "1.0",
        versionCode = 1,
        libVersion = 1.5,
        lang = "all",
        isNsfw = true,
        signatureHash = "test",
        pkgFactory = null,
        sources = sources.asList(),
        icon = null,
        isShared = false,
    )

    private class GallerySource(
        override val name: String,
        host: String,
        override val lang: String = "all",
        override val versionId: Int = 1,
    ) : HttpSource() {
        override val baseUrl = "https://$host"
        override val supportsLatest = true
    }
}
