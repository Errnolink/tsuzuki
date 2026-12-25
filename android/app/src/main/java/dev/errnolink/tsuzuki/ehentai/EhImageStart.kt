package dev.errnolink.tsuzuki.ehentai

/** Tells an image by its first bytes: every format the reader opens, the same seven as `ImageUtil.ImageType`. */
internal object EhImageStart {
    const val LENGTH = 12L

    fun isImage(start: ByteArray): Boolean = with(start) {
        has(0, 0xFF, 0xD8, 0xFF) || // JPEG
            has(0, 0x89, 'P', 'N', 'G') ||
            has(0, 'G', 'I', 'F', '8') ||
            (has(0, 'R', 'I', 'F', 'F') && has(8, 'W', 'E', 'B', 'P')) ||
            has(4, 'f', 't', 'y', 'p') || // AVIF and HEIF
            has(0, 0xFF, 0x0A) || // JPEG XL, bare and in its box
            has(0, 0, 0, 0, 0x0C, 'J', 'X', 'L', ' ')
    }

    private fun ByteArray.has(at: Int, vararg expected: Any) = size >= at + expected.size &&
        expected.withIndex().all { (i, it) -> this[at + i].toInt() and 0xFF == if (it is Char) it.code else it as Int }
}
