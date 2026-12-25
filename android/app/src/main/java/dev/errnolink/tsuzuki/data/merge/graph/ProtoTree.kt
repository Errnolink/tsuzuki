package dev.errnolink.tsuzuki.data.merge.graph

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64

/**
 * A backup as a JSON tree that forgets nothing: fields this version does not know stay in `unknown`
 * (docs/neko-merge/CONTRACT.md, sections 2 and 11).
 */
internal class ProtoMessage(spec: String, private val children: Map<String, ProtoMessage> = emptyMap()) {

    class Field(val number: Int, val name: String, val type: String, val list: Boolean, val optional: Boolean) {
        val default: JsonElement? = when {
            list || optional -> null
            name == "favorite" -> JsonPrimitive(true)
            type == "b" -> JsonPrimitive(false)
            type == "i" || type == "n" -> JsonPrimitive(0L)
            type == "f" -> JsonPrimitive(0f)
            type == "s" -> JsonPrimitive("")
            else -> null
        }
        val wire = when (type) {
            "i", "n", "b" -> VARINT
            "f" -> FIXED32
            else -> BYTES
        }
    }

    val fields = spec.trim().split(Regex(",\\s*")).map { entry ->
        val (number, name, type) = entry.split(" ")
        Field(number.toInt(), name, type.trim('*', '?'), type.startsWith("*"), type.endsWith("?"))
    }
    private val byNumber = fields.associateBy { it.number }

    fun decode(bytes: ByteArray): JsonObject {
        val input = ByteBuffer.wrap(bytes)
        val single = linkedMapOf<String, JsonElement>()
        val lists = linkedMapOf<String, MutableList<JsonElement>>()
        while (input.hasRemaining()) {
            val tag = input.varint()
            val number = (tag ushr 3).toInt()
            val wire = (tag and 7).toInt()
            val field = byNumber[number]
            val value = input.value(wire)
            when {
                field != null && wire == field.wire -> {
                    val element = read(field, value)
                    if (field.list) lists.getOrPut(field.name) { mutableListOf() }.add(element) else single[field.name] = element
                }
                field != null && field.list && wire == BYTES && field.wire == VARINT -> {
                    val packed = ByteBuffer.wrap(value)
                    val target = lists.getOrPut(field.name) { mutableListOf() }
                    while (packed.hasRemaining()) target.add(read(field, packed.value(VARINT)))
                }
                else -> lists.getOrPut(UNKNOWN) { mutableListOf() }.add(
                    JsonObject(
                        mapOf(
                            "n" to JsonPrimitive(number),
                            "w" to JsonPrimitive(wire),
                            "b" to JsonPrimitive(Base64.getEncoder().encodeToString(value)),
                        ),
                    ),
                )
            }
        }
        return canonical(JsonObject(single + lists.mapValues { JsonArray(it.value) }))
    }

    fun encode(tree: JsonObject): ByteArray {
        val out = ByteArrayOutputStream()
        val value = canonical(tree)
        fields.sortedBy { it.number }.forEach { field ->
            val element = value[field.name] ?: return@forEach
            (if (field.list) element.jsonArray else listOf(element)).forEach { out.field(field.number, field.wire, write(field, it)) }
        }
        (value[UNKNOWN] as? JsonArray)?.forEach {
            val raw = it.jsonObject
            out.field(
                raw.getValue("n").jsonPrimitive.long.toInt(),
                raw.getValue("w").jsonPrimitive.long.toInt(),
                Base64.getDecoder().decode(raw.getValue("b").jsonPrimitive.content),
            )
        }
        return out.toByteArray()
    }

    /** One spelling for equal content: defaults and empty lists left out, numbers written the same way. */
    fun canonical(tree: JsonObject): JsonObject {
        val known = fields.mapNotNull { field ->
            val element = tree[field.name] ?: return@mapNotNull null
            val value = if (field.list) JsonArray(element.jsonArray.map { canonical(field, it) }) else canonical(field, element)
            val empty = value == field.default || field.list && (value as JsonArray).isEmpty() ||
                field.type == "y" && value.jsonPrimitive.content.let { it.isEmpty() || it == "{}" }
            if (empty) null else field.name to value
        }
        val unknown = tree[UNKNOWN]?.takeIf { (it as JsonArray).isNotEmpty() }
        val names = fields.mapTo(hashSetOf(UNKNOWN)) { it.name }
        require(tree.keys.all { it in names }) { "Unnamed fields ${tree.keys - names}" }
        return JsonObject(known.toMap() + listOfNotNull(unknown?.let { UNKNOWN to it }))
    }

    private fun canonical(field: Field, value: JsonElement): JsonElement = when (field.type) {
        "i" -> JsonPrimitive(value.jsonPrimitive.long)
        "n" -> JsonPrimitive(value.jsonPrimitive.long.toInt().toLong())
        "b" -> JsonPrimitive(value.jsonPrimitive.boolean)
        "f" -> value.jsonPrimitive.content.toFloat().let { if (it.isFinite()) JsonPrimitive(it) else JsonPrimitive(it.toString()) }
        "s", "y", "r" -> JsonPrimitive(value.jsonPrimitive.content)
        else -> children.getValue(field.type).canonical(value.jsonObject)
    }

    private fun read(field: Field, value: ByteArray): JsonElement = when (field.type) {
        "i" -> JsonPrimitive(ByteBuffer.wrap(value).varint())
        "n" -> JsonPrimitive(ByteBuffer.wrap(value).varint().toInt().toLong())
        "b" -> JsonPrimitive(ByteBuffer.wrap(value).varint() != 0L)
        "f" -> Float.fromBits(Integer.reverseBytes(ByteBuffer.wrap(value).int)).let {
            if (it.isFinite()) JsonPrimitive(it) else JsonPrimitive(it.toString())
        }
        "s" -> JsonPrimitive(utf8(value))
        "y" -> JsonPrimitive(
            try {
                utf8(value).also { require(!it.startsWith(BASE64)) }
            } catch (_: CharacterCodingException) {
                BASE64 + Base64.getEncoder().encodeToString(value)
            },
        )
        "r" -> JsonPrimitive(Base64.getEncoder().encodeToString(value))
        else -> children.getValue(field.type).decode(value)
    }

    private fun write(field: Field, value: JsonElement): ByteArray = when (field.type) {
        "i", "n" -> varint(value.jsonPrimitive.long)
        "b" -> varint(if (value.jsonPrimitive.boolean) 1 else 0)
        "f" -> ByteBuffer.allocate(4).putInt(Integer.reverseBytes(value.jsonPrimitive.content.toFloat().toRawBits())).array()
        "s" -> value.jsonPrimitive.content.encodeToByteArray()
        "y" -> value.jsonPrimitive.content.let {
            if (it.startsWith(BASE64)) Base64.getDecoder().decode(it.removePrefix(BASE64)) else it.encodeToByteArray()
        }
        "r" -> Base64.getDecoder().decode(value.jsonPrimitive.content)
        else -> children.getValue(field.type).encode(value.jsonObject)
    }

    companion object {
        const val UNKNOWN = "unknown"
        private const val BASE64 = "base64:"
        private const val VARINT = 0
        private const val FIXED64 = 1
        private const val BYTES = 2
        private const val FIXED32 = 5

        private fun utf8(value: ByteArray) = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString()

        private fun ByteBuffer.varint(): Long {
            var result = 0L
            for (shift in 0..63 step 7) {
                val byte = get().toLong()
                result = result or ((byte and 0x7f) shl shift)
                if (byte >= 0) return result
            }
            throw IllegalArgumentException("Number too long")
        }

        private fun ByteBuffer.value(wire: Int): ByteArray {
            val size = when (wire) {
                VARINT -> {
                    val start = position()
                    varint()
                    (position() - start).also { position(start) }
                }
                FIXED64 -> 8
                BYTES -> varint().also { require(it in 0..remaining()) { "Field longer than its message" } }.toInt()
                FIXED32 -> 4
                else -> throw IllegalArgumentException("Unsupported wire type $wire")
            }
            return ByteArray(size).also(::get)
        }

        private fun varint(value: Long): ByteArray {
            val out = ByteArrayOutputStream()
            var rest = value
            while (rest and 0x7f.inv() != 0L) {
                out.write((rest and 0x7f or 0x80).toInt())
                rest = rest ushr 7
            }
            out.write(rest.toInt())
            return out.toByteArray()
        }

        private fun ByteArrayOutputStream.field(number: Int, wire: Int, value: ByteArray) {
            write(varint(number.toLong() shl 3 or wire.toLong()))
            if (wire == BYTES) write(varint(value.size.toLong()))
            write(value)
        }

        val CHAPTER = ProtoMessage(
            "1 url s, 2 name s, 3 scanlator s?, 4 read b, 5 bookmark b, 6 lastPageRead i, 7 dateFetch i, 8 dateUpload i, " +
                "9 chapterNumber f, 10 sourceOrder i, 11 lastModifiedAt i, 12 version i, 13 memo y, 905 uploader s?, " +
                "906 isUnavailable b, 907 smartOrder n",
        )
        val HISTORY = ProtoMessage("1 url s, 2 lastRead i, 3 readDuration i")
        val TRACKING = ProtoMessage(
            "1 syncId n, 2 libraryId i, 3 mediaIdInt n, 4 trackingUrl s, 5 title s, 6 lastChapterRead f, 7 totalChapters n, " +
                "8 score f, 9 status n, 10 startedReadingDate i, 11 finishedReadingDate i, 12 private b, 100 mediaId i",
        )
        val EDGE = ProtoMessage(
            "1 isInfoManga b, 2 getChapterUpdates b, 3 chapterSortMode n, 4 chapterPriority n, 5 downloadChapters b, " +
                "6 mergeUrl s, 7 mangaUrl s, 8 mangaSourceId i",
        )
        val MANGA = ProtoMessage(
            "1 source i, 2 url s, 3 title s, 4 artist s?, 5 author s?, 6 description s?, 7 genre *s, 8 status n, " +
                "9 thumbnailUrl s?, 13 dateAdded i, 14 viewer n, 16 chapters *chapter, 17 categories *i, 18 tracking *tracking, " +
                "100 favorite b, 101 chapterFlags n, 103 viewer_flags n?, 104 history *history, 105 updateStrategy n, " +
                "106 lastModifiedAt i, 107 favoriteModifiedAt i?, 108 excludedScanlators *s, 109 version i, 110 notes s, " +
                "111 initialized b, 112 memo y, 600 mergedMangaReferences *edge, 601 flatMetadata r?, 602 customStatus n, " +
                "603 customThumbnailUrl s?, 800 customTitle s?, 801 customArtist s?, 802 customAuthor s?, " +
                "804 customDescription s?, 805 customGenre *s, 900 mergedMangaUrl s?, 901 scanlatorFilter s?, " +
                "902 mergedMangaImageUrl s?, 903 alternativeArtwork s?, 904 mergeMangaList *r",
            mapOf("chapter" to CHAPTER, "tracking" to TRACKING, "history" to HISTORY, "edge" to EDGE),
        )
        val BACKUP = ProtoMessage(
            "1 backupManga *manga, 2 backupCategories *r, 101 backupSources *r, 104 backupPreferences *r, " +
                "105 backupSourcePreferences *r, 106 backupExtensionStores *r, 600 backupSavedSearches *r, 610 backupFeeds *r, " +
                "700 wantedExtensions r?",
            mapOf("manga" to MANGA),
        )
    }
}
