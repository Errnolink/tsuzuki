package dev.errnolink.tsuzuki.extension

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Bundle
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.io.File
import java.lang.invoke.MethodHandles

/** Extensions built for Android 5 and newer, as the stores have them, found and loaded on the oldest and the newest Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = WholeApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExtensionLoadTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun `installed extensions of both library versions load their sources`() {
        install("eu.kanade.tachiyomi.extension.en.one", "1.4.7", ofExtension(OneSource::class.java))
        install("eu.kanade.tachiyomi.extension.all.many", "1.6.2", ofExtension(ManySources::class.java))

        val loaded = ExtensionLoader.loadExtensions(app).map { (it as LoadResult.Success).extension }.sortedBy { it.libVersion }
        assertEquals(listOf(1.4, 1.6), loaded.map { it.libVersion })
        assertEquals(listOf(listOf("One"), listOf("Many EN", "Many DE")), loaded.map { extension -> extension.sources.map { it.name } })
        assertEquals(listOf("en", "all"), loaded.map { it.lang })
        assertEquals(1, loaded.map { it.signatureHash }.distinct().size)
    }

    @Test
    fun `an extension without a signature is refused`() {
        install("eu.kanade.tachiyomi.extension.en.one", "1.4.7", ofExtension(OneSource::class.java), signed = false)
        assertEquals(listOf<LoadResult>(LoadResult.Error), ExtensionLoader.loadExtensions(app))
    }

    @Config(sdk = [29])
    @Test
    fun `each private archive is parsed once when listing installed sources`() {
        val manager = mockk<PackageManager>()
        val context = object : ContextWrapper(app) {
            override fun getPackageManager() = manager
        }
        val dir = File(context.filesDir, "exts").apply { mkdirs() }
        val files = List(40) { File(dir, "parser$it.ext").apply { createNewFile() } }
        val parsed = mutableListOf<String>()
        every { manager.getInstalledPackages(any<Int>()) } returns emptyList()
        every { manager.getPackageArchiveInfo(any<String>(), any<Int>()) } answers {
            val path = firstArg<String>()
            parsed += path
            PackageInfo().apply {
                packageName = File(path).nameWithoutExtension
                versionName = "1.4.1"
                reqFeatures = arrayOf(FeatureInfo().apply { name = "tachiyomi.extension" })
                applicationInfo = ApplicationInfo().apply {
                    metaData = Bundle().apply { putString("tachiyomix.name", path) }
                }
            }
        }
        val start = System.nanoTime()
        val loaded = ExtensionLoader.loadExtensions(context)
        println("MEASURE ${files.size} private extensions: ${parsed.size} archive parses in ${(System.nanoTime() - start) / 1e6}ms")
        assertEquals(List<LoadResult>(files.size) { LoadResult.Error }, loaded)
        assertEquals(files.associate { it.absolutePath to 1 }, parsed.groupingBy { it }.eachCount())
    }

    private fun install(name: String, version: String, source: String, signed: Boolean = true) {
        val certificates = if (signed) arrayOf(Signature("0123abcd")) else emptyArray()
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = name
                versionName = version
                longVersionCode = 7
                reqFeatures = arrayOf(FeatureInfo().apply { this.name = "tachiyomi.extension" })
                signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also {
                    Shadow.extract<ShadowSigningInfo>(it).apply { setSignatures(certificates); setPastSigningCertificates(certificates) }
                }
                applicationInfo = ApplicationInfo().apply {
                    packageName = name
                    this.name = name
                    nonLocalizedLabel = "Tachiyomi: $name"
                    minSdkVersion = 21
                    sourceDir = "/data/app/$name/base.apk"
                    metaData = Bundle().apply {
                        putString("tachiyomi.extension.class", source)
                        putInt("tachiyomi.extension.nsfw", 0)
                    }
                }
            },
        )
    }

    /**
     * A copy of [source] under another name of the same length. The loader asks the system first, and here that is the
     * loader of the tests, which would hand out a second [Source] of its own. It does not know the copy.
     */
    private fun ofExtension(source: Class<*>): String {
        val name = source.name.dropLast(1) + "X"
        runCatching { Class.forName(name, false, source.classLoader) }.onSuccess { return name }
        val bytes = source.classLoader!!.getResourceAsStream(source.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val renamed = String(bytes, Charsets.ISO_8859_1).replace(source.name.replace('.', '/'), name.replace('.', '/'))
        // Not in Android's own MethodHandles, so not known to the compiler here.
        MethodHandles.Lookup::class.java.getMethod("defineClass", ByteArray::class.java)
            .invoke(MethodHandles.lookup(), renamed.toByteArray(Charsets.ISO_8859_1))
        return name
    }

    open class OneSource(override val name: String = "One", override val lang: String = "en") : Source {
        constructor() : this("One", "en")
        override val id = name.hashCode().toLong()
        override val supportsLatest = false
        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(emptyList(), false)
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
            SMangaUpdate(manga, chapters)
        override suspend fun getPageList(chapter: SChapter) = emptyList<Page>()
    }

    class ManySources : SourceFactory {
        override fun createSources() = listOf(OneSource("Many EN", "en"), OneSource("Many DE", "de"))
    }
}
