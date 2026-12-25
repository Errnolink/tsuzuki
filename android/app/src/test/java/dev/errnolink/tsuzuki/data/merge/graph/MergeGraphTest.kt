package dev.errnolink.tsuzuki.data.merge.graph

import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.BACKUP
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

/** Runs every case in docs/neko-merge/fixtures. With TSUZUKI_WRITE_FIXTURES=1 it writes the expected files instead. */
class MergeGraphTest {

    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/neko-merge/fixtures") }.first { it.isDirectory }
    private val pretty = Json { prettyPrint = true }

    private fun cases() = folder.listFiles()!!.filter { it.isDirectory }.sorted()
    private fun legacy(case: File) = BACKUP.canonical(read(case, "legacy.json"))
    private fun read(case: File, name: String) = Json.parseToJsonElement(File(case, name).readText()).jsonObject
    private fun tree(graph: MergeGraph) = GraphJson.encodeToJsonElement(MergeGraph.serializer(), graph).jsonObject
    private fun case(name: String) = convertMerges(legacy(cases().single { it.name.startsWith(name) }))

    private fun everyCase(test: (JsonObject, File) -> Unit): List<DynamicTest> {
        check(cases().size == 15)
        return cases().map { case -> dynamicTest(case.name) { test(legacy(case), case) } }
    }

    @TestFactory
    fun `gives the expected graph and projection`() = everyCase { legacy, case ->
        val graph = convertMerges(legacy)
        val back = projectMerges(graph)
        // What the code gives now, beside the test results: a rented machine sends only those back.
        File("build/test-results/neko-merge/${case.name}").apply { mkdirs() }.let { out ->
            File(out, "graph.json.xml").writeText(pretty.encodeToString(JsonObject.serializer(), tree(graph)) + "\n")
            File(out, "back.json.xml").writeText(pretty.encodeToString(JsonObject.serializer(), back.backup) + "\n")
            GZIPOutputStream(File(out, "legacy.tachibk.xml").outputStream()).use { it.write(BACKUP.encode(legacy)) }
        }
        if (System.getenv("TSUZUKI_WRITE_FIXTURES") == "1") {
            File(case, "graph.json").writeText(pretty.encodeToString(JsonObject.serializer(), tree(graph)) + "\n")
            File(case, "back.json").writeText(pretty.encodeToString(JsonObject.serializer(), back.backup) + "\n")
            GZIPOutputStream(File(case, "legacy.tachibk").outputStream()).use { it.write(BACKUP.encode(legacy)) }
        }
        tree(graph) shouldBe read(case, "graph.json")
        back.backup shouldBe read(case, "back.json")
        back.blocked.shouldBeEmpty()
    }

    @TestFactory
    fun `the protobuf backup is the JSON backup`() = everyCase { legacy, case ->
        val bytes = GZIPInputStream(File(case, "legacy.tachibk").inputStream()).readBytes()
        BACKUP.decode(bytes) shouldBe legacy
        BACKUP.decode(BACKUP.encode(legacy)) shouldBe legacy
        // The app's own reader sees the same, in the original and in the projection.
        listOf(bytes to legacy, projectMerges(convertMerges(legacy)).backup.let { BACKUP.encode(it) to it }).forEach { (wire, tree) ->
            val backup = ProtoBuf.decodeFromByteArray(Backup.serializer(), wire)
            backup.backupManga.map { manga ->
                listOf(
                    manga.source, manga.url, manga.favorite, manga.categories,
                    manga.chapters.map { listOf(it.url, it.read, it.bookmark, it.lastPageRead, it.chapterNumber) },
                    manga.history.map { listOf(it.url, it.lastRead, it.readDuration) },
                    manga.tracking.map { listOf(it.syncId, it.mediaId, it.lastChapterRead, it.private) },
                    manga.mergedMangaReferences.map { listOf(it.mangaSourceId, it.mangaUrl, it.chapterPriority, it.isInfoManga) },
                )
            } shouldBe tree.rows("backupManga").map { manga ->
                listOf(
                    manga.long("source"), manga.text("url"), manga.bool("favorite", true),
                    manga["categories"]?.jsonArray.orEmpty().map { it.jsonPrimitive.long },
                    manga.rows("chapters").map { listOf(it.text("url"), it.bool("read"), it.bool("bookmark"), it.long("lastPageRead"), it.real("chapterNumber")) },
                    manga.rows("history").map { listOf(it.text("url"), it.long("lastRead"), it.long("readDuration")) },
                    manga.rows("tracking").map { listOf(it.long("syncId").toInt(), it.long("mediaId"), it.real("lastChapterRead"), it.bool("private")) },
                    manga.rows("mergedMangaReferences").map {
                        listOf(it.long("mangaSourceId"), it.text("mangaUrl"), it.long("chapterPriority").toInt(), it.bool("isInfoManga"))
                    },
                )
            }
        }
    }

    @TestFactory
    fun `a second conversion changes nothing`() = everyCase { legacy, _ ->
        val graph = convertMerges(legacy)
        val back = projectMerges(graph).backup
        val again = convertMerges(BACKUP.decode(BACKUP.encode(back)))
        tree(again) shouldBe tree(graph)
        projectMerges(again).backup shouldBe back
    }

    @TestFactory
    fun `nothing the reader has is lost`() = everyCase { legacy, _ ->
        val graph = convertMerges(legacy)
        missing(legacy, graph).shouldBeEmpty()
        missing(legacy, convertMerges(projectMerges(graph).backup)).shouldBeEmpty()
        graph.titles.count { it.state.bool("favorite") } + kept(graph).count { it.bool("favorite", true) } shouldBe
            favouriteEntries(legacy)
    }

    @TestFactory
    fun `an old app that drops the manifest keeps progress and links`() = everyCase { legacy, _ ->
        val graph = convertMerges(legacy)
        val owners = graph.titles.mapNotNull { title -> title.wrapper?.let { it.key to title.owner } }.toMap()
        val stripped = projectMerges(graph).backup.mapManga { manga ->
            val memo = runCatching { Json.parseToJsonElement(manga.text("memo")).jsonObject }.getOrNull()
            if (memo == null) manga else JsonObject(manga + ("memo" to JsonPrimitive(JsonObject(memo - "tsuzukiMerge").toString())))
        }
        fun essence(graph: MergeGraph) = graph.titles.map { title ->
            listOf(title.owner, title.state, title.trackers, title.origins.map { origin -> origin.key to origin.releases.map { it.chapter to it.history } })
        }
        essence(convertMerges(stripped, owners)) shouldBe essence(graph)
    }

    @TestFactory
    fun `the order of titles in the file does not matter`() = everyCase { legacy, _ ->
        val turned = JsonObject(legacy + ("backupManga" to JsonArray(legacy.rows("backupManga").reversed())))
        tree(convertMerges(turned)) shouldBe tree(convertMerges(legacy))
    }

    @Test
    fun `random backups lose nothing and settle after one conversion`() {
        var groups = 0
        repeat(3000) { seed ->
            val legacy = BACKUP.canonical(randomBackup(Random(seed)))
            val graph = convertMerges(legacy)
            val projection = projectMerges(graph)
            val again = convertMerges(BACKUP.decode(BACKUP.encode(projection.backup)))
            check(graph == again && projectMerges(again).backup == projection.backup) {
                val gone = graph.titles - again.titles.toSet()
                val come = again.titles - graph.titles.toSet()
                "Seed $seed is not stable\nbefore $gone\nafter $come\nfile ${projection.backup}"
            }
            check(projection.blocked.isEmpty()) { "Seed $seed is blocked" }
            missing(legacy, graph).let { check(it.isEmpty()) { "Seed $seed lost $it" } }
            missing(legacy, again).let { check(it.isEmpty()) { "Seed $seed lost $it on the way back" } }
            groups += graph.titles.count { it.wrapper != null }
        }
        check(groups > 1000) { "Only $groups groups" }
    }

    /** Written by hand from CONTRACT.md, before the expected files existed. */
    @Test
    fun `owners, reviews and quarantine are what the contract says`() {
        fun facts(name: String) = case(name).titles.map { "${it.owner.source}${it.owner.url} ${it.origins.size} ${it.review}" }
        facts("01") shouldContainExactly listOf("1001/title/glass-river 2 []")
        facts("02") shouldContainExactly listOf("2002/b/9 2 []")
        facts("03") shouldContainExactly listOf("1001/a/salt 2 [weakOwner, severalInfo]")
        facts("04") shouldContainExactly listOf("1001/a/dust 2 []", "1001/a/kite 2 []")
        facts("05") shouldContainExactly listOf("1001/a/fern 2 []")
        facts("06") shouldContainExactly listOf("1001/a/two 2 []")
        facts("07") shouldContainExactly listOf("1001/a/orbit 3 []", "9010/lost/shell 2 []")
        facts("08") shouldContainExactly listOf("1001/a/quill 2 []")
        facts("09") shouldContainExactly listOf("3003/c/free 1 []")
        facts("10") shouldContainExactly listOf("1001/a/moth 1 []")
        facts("11") shouldContainExactly listOf("${Long.MIN_VALUE}/n/z 3 [weakOwner]")
        facts("12") shouldContainExactly listOf("1001/a/loom 2 [trackers]")
        facts("13") shouldContainExactly listOf("1001/a/dune 2 [recovery]")
        facts("14") shouldContainExactly listOf("1001/a/twice 1 []", "1001/a/vale 3 [severalFavorites, weakOwner]")
        case("09").quarantine.map { it.reason to it.records.size } shouldContainExactly listOf("sharedPart" to 5)
        case("10").quarantine.map { it.reason } shouldContainExactly listOf("noParts", "noParts")
        case("10").retired.map { it.text("url") } shouldContainExactly listOf("/a/moth")
    }

    @Test
    fun `values with several candidates follow the contract`() {
        val info = case("03").titles.single()
        info.infoOrigin.url shouldBe "/a/salt"
        listOf("title", "artist", "customTitle", "notes").map { info.state.text(it) } shouldContainExactly
            listOf("Salt Lanterns A", "Made Up", "Lanterns", "part note")
        info.conflicts.map { it.field } shouldContainExactly listOf("infoOrigin", "customTitle")

        val kite = case("04").titles.last()
        kite.state.bool("favorite") shouldBe true
        kite.state.long("dateAdded") shouldBe 1650000000000
        kite.state["categories"] shouldBe Json.parseToJsonElement("[1,2,3]")
        case("04").titles.first().state.bool("favorite") shouldBe false

        val fern = case("05").titles.single().origins.first().releases.first()
        listOf(fern.chapter.bool("read"), fern.chapter.bool("bookmark")) shouldContainExactly listOf(true, true)
        listOf(fern.history!!.long("lastRead"), fern.history!!.long("readDuration")) shouldContainExactly listOf(1701000009000, 9000)
        listOf(fern.chapterVariants.size, fern.historyVariants.size) shouldContainExactly listOf(2, 2)

        val loom = case("12").titles.single()
        loom.blockedTrackers shouldContainExactly listOf(1L, 4L)
        loom.trackers.map { listOf(it.long("syncId"), it.real("lastChapterRead"), it.bool("private")) } shouldContainExactly
            listOf(listOf(1L, 8f, false), listOf(2L, 20f, true), listOf(3L, 9f, false), listOf(4L, 3f, false))
        loom.trackerRecords.size shouldBe 9

        case("07").titles.first().origins.map { it.role } shouldContainExactly listOf(Role.primary, Role.attached, Role.pending)
        case("13").titles.single().recovery.map { it.url to it.candidates.size } shouldContainExactly listOf("/chapter/1" to 1, "/x/2" to 0)
    }

    @Test
    fun `an old app's reading counts, its other changes wait`() {
        val graph = case("01")
        val changed = projectMerges(graph).backup.mapManga { manga ->
            when (manga.long("source")) {
                MERGED_SOURCE_ID -> JsonObject(
                    manga + mapOf(
                        "favorite" to JsonPrimitive(false),
                        "mergedMangaReferences" to JsonArray(manga.rows("mergedMangaReferences").dropLast(1)),
                    ),
                )
                2002L -> JsonObject(
                    manga + ("favorite" to JsonPrimitive(true)) +
                        ("chapters" to JsonArray(manga.rows("chapters").map { JsonObject(it + ("read" to JsonPrimitive(true))) })),
                )
                else -> manga
            }
        }
        val title = convertMerges(changed).titles.single()
        title.state.bool("favorite") shouldBe true
        title.origins.map { it.key.source } shouldContainExactly listOf(1001L, 2002L)
        title.origins.last().releases.all { it.chapter.bool("read") } shouldBe true
        title.conflicts.map { it.field } shouldContainExactly listOf("peer:favorite", "peer:edges", "peer:favorite")
        title.review shouldContain "peer"
        val again = projectMerges(MergeGraph(listOf(title))).backup
        convertMerges(again).titles.single() shouldBe title
    }

    @Test
    fun `a new group gets a parent for the way, unless its address is taken`() {
        val native = case("01").titles.single().copy(wrapper = null)
        val back = projectMerges(MergeGraph(listOf(native)))
        back.backup.rows("backupManga").map { it.long("source") } shouldContainExactly listOf(1001L, 2002L, MERGED_SOURCE_ID)
        convertMerges(back.backup).titles.single() shouldBe native

        val tombstone = Json.parseToJsonElement("""{"source":6969,"url":"/title/glass-river","favorite":false}""").jsonObject
        val taken = projectMerges(MergeGraph(listOf(native), retired = listOf(tombstone)))
        taken.blocked shouldContainExactly listOf(native)
        taken.backup.rows("backupManga") shouldContainExactly listOf(tombstone)

        val withoutParent = back.backup.rows("backupManga").filter { it.long("source") != MERGED_SOURCE_ID }
        convertMerges(JsonObject(mapOf("backupManga" to JsonArray(withoutParent)))).quarantine.single().reason shouldBe "parentMissing"
    }

    @Test
    fun `a detached origin stays out of the old group and comes back`() {
        val title = case("07").titles.first()
        val detached = title.copy(origins = title.origins.map { if (it.key.source == 9009L) it.copy(role = Role.detached) else it })
        val back = projectMerges(MergeGraph(listOf(detached))).backup
        back.rows("backupManga").last().rows("mergedMangaReferences").none { it.long("mangaSourceId") == 9009L } shouldBe true
        convertMerges(back).titles.single() shouldBe detached
    }

    @Test
    fun `the field table is the app's backup format`() {
        listOf(
            ProtoMessage.CHAPTER to BackupChapter.serializer(), ProtoMessage.HISTORY to BackupHistory.serializer(),
            ProtoMessage.TRACKING to BackupTracking.serializer(), ProtoMessage.EDGE to BackupMergedMangaReference.serializer(),
            ProtoMessage.MANGA to BackupManga.serializer(), BACKUP to Backup.serializer(),
        ).forEach { (message, serializer) ->
            val descriptor = serializer.descriptor
            message.fields.associate { it.name to it.number } shouldBe (0 until descriptor.elementsCount).associate { index ->
                descriptor.getElementName(index) to descriptor.getElementAnnotations(index).filterIsInstance<ProtoNumber>().single().number
            }
        }
    }

    private fun JsonObject.long(name: String) = this[name]?.jsonPrimitive?.long ?: 0L
    private fun JsonObject.real(name: String) = this[name]?.jsonPrimitive?.content?.toFloat() ?: 0f
    private fun file(records: List<JsonObject>) = BACKUP.canonical(JsonObject(mapOf("backupManga" to JsonArray(records))))
    private fun merged(graph: MergeGraph) = graph.titles.filter { it.wrapper != null || it.origins.size > 1 }

    @TestFactory
    fun `the native form gives the same title back`() = everyCase { legacy, _ ->
        merged(convertMerges(legacy)).forEach { title ->
            val records = nativeRecords(title, 7)
            records.none { it.long("source") == MERGED_SOURCE_ID } shouldBe true
            val again = convertMerges(file(records))
            again.quarantine.shouldBeEmpty()
            GraphJson.encodeToJsonElement(GraphTitle.serializer(), again.titles.single()) shouldBe
                GraphJson.encodeToJsonElement(GraphTitle.serializer(), title)
        }
    }

    @Test
    fun `a listing left out of a native delta has no reading, not an unread chapter`() {
        val title = merged(case("14")).first { it.origins.any { origin -> origin.role != Role.primary && origin.releases.isNotEmpty() } }
        val again = convertMerges(file(nativeRecords(title, 7, riding = emptySet()))).titles.single()
        again.origins.map { it.key } shouldBe title.origins.map { it.key }
        again.origins.drop(1).all { it.releases.isEmpty() && it.header == null } shouldBe true
        again.origins.first() shouldBe title.origins.first()
    }

    @Test
    fun `a chapter marked unread in the new app stays unread for a partner that knows it`() {
        val title = merged(case("15")).first()
        val unread = title.copy(
            origins = title.origins.map { origin ->
                origin.copy(releases = origin.releases.map { it.copy(chapter = JsonObject(it.chapter - "read" - "lastPageRead")) })
            },
        )
        val again = convertMerges(file(nativeRecords(unread, 8))).titles.single()
        again.origins.flatMap { it.releases }.none { it.chapter.bool("read") } shouldBe true
    }

    @Test
    fun `two native titles that name one listing are kept whole`() {
        val title = merged(case("01")).first()
        val other = title.copy(
            owner = OriginKey(9009, "/other"),
            origins = listOf(title.origins.first().copy(key = OriginKey(9009, "/other"), header = JsonObject(mapOf("source" to JsonPrimitive(9009L), "url" to JsonPrimitive("/other"))))) +
                title.origins.drop(1),
        )
        val graph = convertMerges(file(nativeRecords(title, 1) + nativeRecords(other, 1).take(1)))
        graph.titles.shouldBeEmpty()
        graph.quarantine.single().reason shouldBe "sharedPart"
    }

    /** Contract 1.1, X1: the manifest holds the state of the result row, so a chapter an old app drops comes back read. */
    @Test
    fun `case 15 - a chapter with two rows comes back read after an old app dropped it`() {
        val graph = case("15")
        val origin = graph.titles.single().origins.single()
        val doubled = origin.releases.single { it.chapter.text("url") == "/e/1/1" }
        doubled.chapter.bool("read") shouldBe true
        doubled.chapter.long("lastPageRead") shouldBe 0
        doubled.chapterVariants.map { it.long("lastPageRead") } shouldBe listOf(3L)

        val projection = projectMerges(graph).backup
        val manifest = Json.parseToJsonElement(projection.rows("backupManga").single { it.long("source") == 5005L }.text("memo"))
            .jsonObject.getValue("tsuzukiMerge").jsonObject
        val stored = manifest.getValue("title").jsonObject.getValue("origins").jsonArray.first().jsonObject
            .getValue("releases").jsonArray.first().jsonObject
        val state = stored.getValue("chapter").jsonObject
        state.bool("read") shouldBe true
        state.long("lastPageRead") shouldBe 0
        ("bookmark" in state) shouldBe false
        stored.getValue("history").jsonObject.let {
            it.long("lastRead") shouldBe 1700000000200L
            it.long("readDuration") shouldBe 50L
        }

        // The old app keeps one row for a chapter and drops the one it does not know; here it loses both.
        val dropped = projection.mapManga { manga ->
            if (manga.long("source") != 5005L) manga else JsonObject(
                manga + mapOf(
                    "chapters" to JsonArray(manga.rows("chapters").filter { it.text("url") != "/e/1/1" }),
                    "history" to JsonArray(manga.rows("history").filter { it.text("url") != "/e/1/1" }),
                ),
            )
        }
        val back = convertMerges(dropped).titles.single().origins.single().releases.single { it.chapter.text("url") == "/e/1/1" }
        back.chapter.bool("read") shouldBe true
        back.chapter.long("lastPageRead") shouldBe 0
        back.chapterVariants.map { it.long("lastPageRead") } shouldBe listOf(3L)
        back.history?.long("lastRead") shouldBe 1700000000200L
        back.history?.long("readDuration") shouldBe 50L
        back.historyVariants.map { it.long("lastRead") } shouldBe listOf(1700000000100L, 1700000000200L)
        // And once more, with the file as the old app now has it: nothing moves.
        val again = convertMerges(projectMerges(convertMerges(dropped)).backup)
        tree(again) shouldBe tree(convertMerges(dropped))
    }

    /** Contract 1.1, X4: a memo that was not an object stays the stored one; what an old app added is kept as a conflict. */
    @Test
    fun `a memo an old app added an entry to keeps its stored text and names the entry`() {
        val base = case("01")
        val plain = projectMerges(base).backup
        val key = base.titles.first().owner
        fun isOwner(manga: JsonObject) = manga.long("source") == key.source && manga.text("url") == key.url
        val owner = plain.rows("backupManga").first(::isOwner)
        val manifest = Json.parseToJsonElement(owner.text("memo")).jsonObject.getValue("tsuzukiMerge").jsonObject
            .let { JsonObject(it + ("memo" to JsonPrimitive("notes: keep  { spaced }"))) }
        val original = "notes: keep  { spaced }"
        val withStored = plain.mapManga { manga ->
            if (!isOwner(manga)) manga else JsonObject(
                manga + ("memo" to JsonPrimitive(JsonObject(mapOf("tsuzukiMerge" to manifest)).toString())),
            )
        }
        val touched = withStored.mapManga { manga ->
            if (!isOwner(manga)) manga else JsonObject(
                manga + ("memo" to JsonPrimitive(JsonObject(mapOf("tsuzukiMerge" to manifest, "added" to JsonPrimitive(1L))).toString())),
            )
        }
        val title = convertMerges(touched).titles.first()
        val header = title.origins.first { it.key == title.owner }.header!!
        header.text("memo") shouldBe original
        val conflict = title.conflicts.single { it.field == "peer:memo" }
        conflict.from shouldBe title.owner
        conflict.lost.let { it as JsonObject }.keys shouldBe setOf("added")
        title.review shouldContain "peer"
    }

    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content.orEmpty()
    private fun JsonObject.bool(name: String, default: Boolean = false) = this[name]?.jsonPrimitive?.boolean ?: default
    private fun JsonObject.rows(name: String) = this[name]?.jsonArray?.map { it.jsonObject }.orEmpty()
    private fun JsonObject.mapManga(change: (JsonObject) -> JsonObject) =
        BACKUP.canonical(JsonObject(this + ("backupManga" to JsonArray(rows("backupManga").map(change)))))

    private fun kept(graph: MergeGraph) = graph.retired + graph.quarantine.flatMap { it.records }

    /** Groups count once, records outside a converted group as they are. */
    private fun favouriteEntries(legacy: JsonObject): Int {
        val graph = convertMerges(legacy)
        val groups = graph.titles.map { title -> title.origins.map { it.key } + listOfNotNull(title.wrapper?.key) }
        val records = legacy.rows("backupManga")
        return groups.count { keys -> records.any { it.bool("favorite", true) && OriginKey(it.long("source"), it.text("url")) in keys } } +
            kept(graph).count { it.bool("favorite", true) }
    }

    /** Every read mark, page, bookmark, history time and tracker of [legacy] that [graph] can not show. */
    private fun missing(legacy: JsonObject, graph: MergeGraph): List<String> {
        val found = mutableListOf<String>()
        val whole = kept(graph)
        legacy.rows("backupManga").filter { it !in whole }.forEach { manga ->
            val key = OriginKey(manga.long("source"), manga.text("url"))
            val title = graph.titles.single { title -> title.wrapper?.key == key || title.origins.any { it.key == key } }
            val origin = title.origins.firstOrNull { it.key == key }
            manga.rows("chapters").forEach { row ->
                val release = origin?.releases?.singleOrNull { it.chapter.text("url") == row.text("url") }
                val live = release?.chapter
                val there = if (origin == null) {
                    title.recovery.any { row in it.chapters }
                } else {
                    live != null && (live == row || row in release.chapterVariants) &&
                        live.bool("read") >= row.bool("read") && live.bool("bookmark") >= row.bool("bookmark") &&
                        (live.bool("read") > row.bool("read") || live.long("lastPageRead") >= row.long("lastPageRead"))
                }
                if (!there) found += "$key chapter $row"
            }
            manga.rows("history").forEach { row ->
                val release = origin?.releases?.singleOrNull { it.chapter.text("url") == row.text("url") }
                val live = release?.history
                val there = when {
                    origin == null -> title.recovery.any { row in it.history }
                    release == null -> row in origin.orphanHistory
                    else -> live != null && (live == row || row in release.historyVariants) &&
                        live.long("lastRead") >= row.long("lastRead") && live.long("readDuration") >= row.long("readDuration")
                }
                if (!there) found += "$key history $row"
            }
            manga.rows("tracking").forEach { row ->
                val active = title.trackers.singleOrNull { it.long("syncId") == row.long("syncId") }
                if (TrackerRecord(key, row) !in title.trackerRecords || active == null) found += "$key tracker $row"
            }
        }
        return found
    }
}
