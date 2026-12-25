package eu.kanade.tachiyomi.extension.util

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ExtensionLoaderAtomicTest {
    @Test
    fun `creates folder and replaces read only target`() {
        val dir = createTempDirectory().toFile(); val target = File(dir, "exts/ext.pkg.ext"); val source = File(dir, "new").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(ExtensionLoader.replaceExtensionFileAtomically(source, target)); assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes()); assertTrue(target.canRead())
    }

    @Test
    fun `failed source keeps old target and leaves no temp`() {
        val dir = createTempDirectory().toFile(); val target = File(dir, "ext.pkg.ext").apply { writeText("old"); setReadOnly() }
        assertFalse(ExtensionLoader.replaceExtensionFileAtomically(File(dir, "missing"), target)); assertEquals("old", target.readText()); assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `different extension installs can run together`() {
        val dir = createTempDirectory().toFile(); val a = File(dir, "a").apply { writeText("a") }; val b = File(dir, "b").apply { writeText("b") }
        val x = Thread { assertTrue(ExtensionLoader.replaceExtensionFileAtomically(a, File(dir, "a.ext"))) }; val y = Thread { assertTrue(ExtensionLoader.replaceExtensionFileAtomically(b, File(dir, "b.ext"))) }
        x.start(); y.start(); x.join(); y.join(); assertEquals("a", File(dir, "a.ext").readText()); assertEquals("b", File(dir, "b.ext").readText())
    }
}
