package dev.errnolink.tsuzuki.sync

import android.app.Application
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MergeFencesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val owner = OriginKey(1, "/owl")

    @Test
    fun `the next sync sees both edits after reopening the file`() {
        MergeFences.of(app).bump(owner)
        MergeFences.of(app).bump(owner)
        assertEquals(2L, MergeFences.of(app).load().getValue(owner).generation)
    }

    @Test
    fun `a denied replacement leaves the previous fence intact and the next edit can retry`() {
        assumeTrue("Only Windows denies replacement of a read-only file in a writable directory", File.separatorChar == '\\')
        val file = File(app.noBackupFilesDir, "fences")
        MergeFences(file).bump(owner)
        val previous = file.readBytes()
        assertTrue(file.setReadOnly())
        try {
            MergeFences(file).bump(owner)
            assertArrayEquals(previous, file.readBytes())
            assertFalse(File(file.path + ".new").exists())
        } finally {
            assertTrue(file.setWritable(true))
        }
        MergeFences(file).bump(owner)
        assertEquals(2L, MergeFences(file).load().getValue(owner).generation)
    }
}
