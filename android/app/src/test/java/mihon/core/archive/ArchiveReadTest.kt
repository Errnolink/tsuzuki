package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class ArchiveReadTest {
    /** Like the archive library: writes as much as fits between position and limit. */
    private fun source(size: Int): (ByteBuffer) -> Unit {
        var left = size
        return { buffer ->
            val count = minOf(left, buffer.remaining())
            repeat(count) { buffer.put(7) }
            left -= count
        }
    }

    @Test
    fun `a read never gives more than was asked for and leaves the rest of the array alone`() {
        val array = ByteArray(16)
        assertEquals(4, readInto(ByteBuffer.wrap(array, 3, 4), source(100)))
        assertArrayEquals(ByteArray(16) { if (it in 3..6) 7 else 0 }, array)
    }

    @Test
    fun `short reads, the end and empty requests are told apart`() {
        val array = ByteArray(8)
        val source = source(5)
        assertEquals(3, readInto(ByteBuffer.wrap(array, 2, 3), source))
        assertEquals(0, readInto(ByteBuffer.wrap(array, 5, 0), source))
        assertEquals(2, readInto(ByteBuffer.wrap(array, 0, 8), source))
        assertEquals(-1, readInto(ByteBuffer.wrap(array, 0, 8), source))
    }
}
