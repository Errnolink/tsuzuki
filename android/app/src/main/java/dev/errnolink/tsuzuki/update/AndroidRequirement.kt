package dev.errnolink.tsuzuki.update

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** What Android version a release needs: from its notes before the download, from the APK after it. */
object AndroidRequirement {

    // A line of its own, such as "**Requires Android 10 or newer**". "Glass requires Android 13" is not one.
    private val notesLine = Regex(
        """^[\s>*_#-]*(?:requires|needs) android (\d+(?:\.\d+)?L?)(?:\+|\s+(?:or|and)\s+(?:newer|later|higher|above|up))?[\s*_.!]*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    /** The API level the notes ask for, or null when they do not say. */
    fun fromNotes(notes: String?): Int? =
        notes?.let(notesLine::find)?.groupValues?.get(1)?.let(::sdkOf)

    fun sdkOf(version: String): Int? = when (val name = version.uppercase()) {
        "8", "8.0" -> 26
        "8.1" -> 27
        "9", "9.0" -> 28
        "10", "10.0" -> 29
        "11", "11.0" -> 30
        "12", "12.0" -> 31
        "12L", "12.1" -> 32
        else -> name.substringBefore('.').toIntOrNull()?.takeIf { it >= 13 }?.plus(20)
    }

    fun versionOf(sdk: Int): String = when (sdk) {
        26 -> "8"
        27 -> "8.1"
        28 -> "9"
        29 -> "10"
        30 -> "11"
        31 -> "12"
        32 -> "12L"
        else -> (sdk - 20).toString()
    }

    /**
     * The lowest API level an APK installs on, or null when it can not be read. The package manager can not be asked:
     * it returns nothing at all for an APK that is too new for the phone, the same as for a broken one.
     */
    fun fromApk(apk: File): Int? = runCatching {
        ZipFile(apk).use { zip ->
            val manifest = zip.getEntry("AndroidManifest.xml") ?: return null
            minSdkOf(zip.getInputStream(manifest).use { it.readBytes() })
        }
    }.getOrNull()

    /** Walks the chunks of a compiled manifest to its uses-sdk element, the one that names both API levels. */
    private fun minSdkOf(manifest: ByteArray): Int? {
        val xml = ByteBuffer.wrap(manifest).order(ByteOrder.LITTLE_ENDIAN)
        var attributeIds = IntArray(0)
        var at = xml.getShort(2).toInt()
        while (at + CHUNK_HEADER <= manifest.size) {
            val size = xml.getInt(at + 4)
            if (size < CHUNK_HEADER) return null
            when (xml.getShort(at).toInt()) {
                RESOURCE_MAP -> attributeIds = IntArray((size - CHUNK_HEADER) / 4) { xml.getInt(at + CHUNK_HEADER + it * 4) }
                START_ELEMENT -> {
                    val element = at + xml.getShort(at + 2)
                    val first = element + xml.getShort(element + 8)
                    val length = xml.getShort(element + 10).toInt()
                    val numbers = (0 until xml.getShort(element + 12)).associate { index ->
                        val attribute = first + index * length
                        val isNumber = xml.get(attribute + 15).toInt() in NUMBER_TYPES
                        attributeIds.getOrNull(xml.getInt(attribute + 4)) to xml.getInt(attribute + 16).takeIf { isNumber }
                    }
                    if (MIN_SDK_VERSION in numbers && TARGET_SDK_VERSION in numbers) return numbers[MIN_SDK_VERSION]
                }
            }
            at += size
        }
        return null
    }

    private const val CHUNK_HEADER = 8
    private const val RESOURCE_MAP = 0x0180
    private const val START_ELEMENT = 0x0102
    private const val MIN_SDK_VERSION = 0x0101020c
    private const val TARGET_SDK_VERSION = 0x01010270
    private val NUMBER_TYPES = 0x10..0x11
}
