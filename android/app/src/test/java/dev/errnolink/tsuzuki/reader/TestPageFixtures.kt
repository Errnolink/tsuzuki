package dev.errnolink.tsuzuki.reader

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Deterministic in-memory PNG generator for reader benchmarks and regression tests.
 * Uses 8-bit grayscale PNG scanlines with deflate compression so even a 1,200 x 30,000 px tall
 * strip builds in milliseconds without allocating a 144 MB ARGB bitmap in the test harness.
 */
object TestPageFixtures {

    const val NORMAL_WIDTH = 1080
    const val NORMAL_HEIGHT = 1600
    const val TALL_STRIP_WIDTH = 1200
    const val TALL_STRIP_HEIGHT = 30_000
    const val WIDE_SPREAD_WIDTH = 2400
    const val WIDE_SPREAD_HEIGHT = 1600

    /** Generates a valid grayscale PNG of [width] x [height] pixels. */
    fun generatePng(width: Int, height: Int, shade: Int = 0xE0): ByteArray {
        val out = ByteArrayOutputStream(4096)
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        // IHDR: width, height, bitDepth=8, colorType=0 (grayscale), compression=0, filter=0, interlace=0
        val ihdr = ByteArrayOutputStream(13).apply {
            DataOutputStream(this).apply {
                writeInt(width)
                writeInt(height)
                writeByte(8)
                writeByte(0)
                writeByte(0)
                writeByte(0)
                writeByte(0)
            }
        }.toByteArray()
        writeChunk(out, "IHDR", ihdr)

        // IDAT: stream compressed scanlines without materializing width * height bytes at once
        val idat = ByteArrayOutputStream(4096)
        val deflater = Deflater(Deflater.BEST_SPEED)
        val scanline = ByteArray(1 + width)
        scanline[0] = 0 // Filter type None
        val fill = (shade and 0xFF).toByte()
        for (x in 1..width) {
            scanline[x] = fill
        }
        val compressBuf = ByteArray(8192)
        for (y in 0 until height) {
            deflater.setInput(scanline)
            while (!deflater.needsInput()) {
                val n = deflater.deflate(compressBuf)
                if (n > 0) idat.write(compressBuf, 0, n)
            }
        }
        deflater.finish()
        while (!deflater.finished()) {
            val n = deflater.deflate(compressBuf)
            if (n > 0) idat.write(compressBuf, 0, n)
        }
        deflater.end()
        writeChunk(out, "IDAT", idat.toByteArray())

        // IEND
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** Generates [count] distinct valid normal-sized manga pages (default 100 x 1080x1600). */
    fun generateNormalPages(count: Int = 100): List<ByteArray> {
        val base = generatePng(NORMAL_WIDTH, NORMAL_HEIGHT, shade = 0xD8)
        return List(count) { index ->
            if (index == 0) base else base.copyOf()
        }
    }

    /** Generates a valid 1,200 x 30,000 px webtoon tall strip PNG. */
    fun generateTallStrip(): ByteArray = generatePng(TALL_STRIP_WIDTH, TALL_STRIP_HEIGHT, shade = 0xC8)

    /** Generates a valid 2,400 x 1,600 px wide double-page spread PNG. */
    fun generateWideSpread(): ByteArray = generatePng(WIDE_SPREAD_WIDTH, WIDE_SPREAD_HEIGHT, shade = 0xB8)

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val dos = DataOutputStream(out)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        dos.writeInt(data.size)
        dos.write(typeBytes)
        dos.write(data)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        dos.writeInt(crc.value.toInt())
    }
}
