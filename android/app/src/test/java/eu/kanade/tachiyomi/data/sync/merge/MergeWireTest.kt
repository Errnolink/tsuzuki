package eu.kanade.tachiyomi.data.sync.merge

import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.Origin
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.CHAPTER
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.HISTORY
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.MANGA
import dev.errnolink.tsuzuki.data.merge.graph.ProtoMessage.Companion.TRACKING
import dev.errnolink.tsuzuki.data.merge.graph.Release
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.data.merge.graph.convertMerges
import dev.errnolink.tsuzuki.data.merge.graph.nativeRecords
import dev.errnolink.tsuzuki.data.merge.graph.oldRecords
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.MergeEditGate
import dev.errnolink.tsuzuki.sync.MergeEditRefusal
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.sync.NekoMergeExchange
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.SyncManager
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.io.File
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir

/**
 * The exchange of docs/neko-merge/EXCHANGE.md between made-up apps, on pure functions. The partners are [Device]s:
 * a library in the stored form, what it remembers between syncs, and nothing else.
 */
class MergeWireTest {

    private val owl = OriginKey(1, "/owl")
    private val fern = OriginKey(2, "/fern")
    private val kite = OriginKey(3, "/kite")
    private val parent = OriginKey(MERGED_SOURCE_ID, "/owl")

    // ---- a made-up title -----------------------------------------------------------------------

    private fun chapter(url: String, page: Int = 0, read: Boolean = false, bookmark: Boolean = false, at: Long = 10, version: Long = 2) = CHAPTER.canonical(
        JsonObject(
            mapOf(
                "url" to JsonPrimitive(url),
                "name" to JsonPrimitive("Chapter $url"),
                "lastPageRead" to JsonPrimitive(page.toLong()),
                "read" to JsonPrimitive(read),
                "bookmark" to JsonPrimitive(bookmark),
                "lastModifiedAt" to JsonPrimitive(at),
                "version" to JsonPrimitive(version),
            ),
        ),
    )

    private fun history(url: String, at: Long, duration: Long) =
        HISTORY.canonical(JsonObject(mapOf("url" to JsonPrimitive(url), "lastRead" to JsonPrimitive(at), "readDuration" to JsonPrimitive(duration))))

    private fun release(url: String, page: Int = 0, read: Boolean = false, bookmark: Boolean = false, at: Long = 10, readAt: Long = 0, duration: Long = 0, version: Long = 2) =
        Release(chapter(url, page, read, bookmark, at, version), history(url, readAt, duration).takeIf { readAt > 0 })

    private fun header(key: OriginKey, favorite: Boolean = true, version: Long = 1) = MANGA.canonical(
        JsonObject(
            mapOf(
                "source" to JsonPrimitive(key.source),
                "url" to JsonPrimitive(key.url),
                "title" to JsonPrimitive("Title ${key.url}"),
                "favorite" to JsonPrimitive(favorite),
                "version" to JsonPrimitive(version),
            ),
        ),
    )

    private val state = JsonObject(mapOf("favorite" to JsonPrimitive(true), "title" to JsonPrimitive("Title /owl")))

    private fun tracker(chapter: Float, service: Long = 1, media: Long = 77) = TRACKING.canonical(
        JsonObject(
            mapOf(
                "syncId" to JsonPrimitive(service),
                "mediaId" to JsonPrimitive(media),
                "lastChapterRead" to JsonPrimitive(chapter),
                "status" to JsonPrimitive(1L),
            ),
        ),
    )

    /** A merged title: owl is the main, fern is attached, with the reading given. */
    private fun title(
        own: List<Release> = listOf(release("/1", page = 3), release("/2")),
        other: List<Release> = listOf(release("/1"), release("/2", page = 7, readAt = 500, duration = 60)),
        otherRole: Role = Role.attached,
        kite: Origin? = null,
        ownVersion: Long = 1,
        trackers: List<JsonObject> = emptyList(),
        categories: List<Long> = emptyList(),
        favorite: Boolean = true,
    ) = GraphTitle(
        owner = owl,
        state = JsonObject(
            mapOf("favorite" to JsonPrimitive(favorite), "title" to JsonPrimitive("Title /owl")) +
                if (categories.isEmpty()) emptyMap() else mapOf("categories" to JsonArray(categories.map(::JsonPrimitive))),
        ),
        infoOrigin = owl,
        trackers = trackers,
        origins = listOf(
            Origin(owl, role = Role.primary, header = header(owl, version = ownVersion), releases = own),
            Origin(fern, role = otherRole, header = header(fern, favorite = false), releases = other),
        ) + listOfNotNull(kite),
    )

    private fun kiteOrigin(vararg releases: Release) = Origin(kite, role = Role.attached, header = header(kite, false), releases = releases.toList())

    private fun backup(records: List<JsonObject>) = Backup(backupManga = records.map(MergeWire::manga))

    /** The title as a phone keeps it: the projection. */
    private fun stored(title: GraphTitle, generation: Long = 0) = backup(oldRecords(title, generation))

    /** The same from the app he has now, which knows no manifest. */
    private fun plainOld(title: GraphTitle, change: (BackupManga) -> Unit = {}) =
        stored(title).let { it.copy(backupManga = it.backupManga.onEach { manga -> manga.memo = ByteArray(0); change(manga) }) }

    private fun native(title: GraphTitle, generation: Long) = backup(nativeRecords(title, generation))

    private fun held(title: GraphTitle, generation: Long = 0) = MergeWire.held(stored(title, generation), emptyMap())

    private fun nothing() = MergeWire.held(Backup(), emptyMap())

    private fun Staged.only() = remembered.single()
    private fun GraphTitle.members() = origins.filter { it.role != Role.detached }.map { it.key }
    private fun GraphTitle.release(key: OriginKey, url: String) =
        origins.first { it.key == key }.releases.first { it.chapter["url"]!!.jsonPrimitive.content == url }

    private fun chapter(backup: Backup, key: OriginKey, url: String) =
        backup.backupManga.single { it.source == key.source && it.url == key.url }.chapters.single { it.url == url }

    private fun sources(backup: Backup) = backup.backupManga.map { it.source }

    /** A phone or a hub that knows the contract. What it stages it writes over its library, as the store does. */
    private inner class Device(var library: Backup, var fences: Map<OriginKey, Known> = emptyMap()) {
        fun sends(riding: Backup = library) = MergeWire.outgoing(library, riding, fences)

        fun takes(answer: Backup, since: Long = 0): Staged {
            val staged = MergeWire.stage(answer, MergeWire.held(library, fences), since)
            val placed = staged.remembered.flatMap { MergeWire.keysOf(it.title) }.toSet()
            val rest = library.backupManga.filter { OriginKey(it.source, it.url) !in placed }
            library = Backup(backupManga = rest + staged.remembered.flatMap { oldRecords(it.title, 0) }.map(MergeWire::manga))
            fences = fences + staged.remembered.associate { it.title.owner to Known(it.generation, it.title) }
            return staged
        }

        val title get() = MergeWire.held(library, fences).byKey.getValue(owl).title!!
        fun edit(generation: Long, change: (GraphTitle) -> GraphTitle) {
            library = stored(change(title))
            fences = fences + (owl to Known(generation, null))
        }
    }

    private fun round(phone: Device, hub: Device) {
        hub.takes(phone.sends())
        phone.takes(hub.sends())
    }

    // ---- the switch ----------------------------------------------------------------------------

    @Test
    fun `with the switch on capability is asked and old partners are refused, with it off neither happens`() {
        NekoMergeExchange.ENABLED shouldBe true
        NekoMergeExchange.asked("chapter-delta,neko-merge-1") shouldBe true
        NekoMergeExchange.asked("chapter-delta") shouldBe false
        NekoMergeExchange.asked("chapter-delta,neko-merge-1", switchOn = false) shouldBe false
        NekoMergeExchange.asked("neko-merge-1", switchOn = true) shouldBe true
        NekoMergeExchange.capsHeader(native = false, chapterDelta = true) shouldBe "chapter-delta"
        NekoMergeExchange.capsHeader(native = false, chapterDelta = false) shouldBe null
        NekoMergeExchange.capsHeader(native = true, chapterDelta = false) shouldBe "neko-merge-1"
        NekoMergeExchange.capsHeader(native = true, chapterDelta = true) shouldBe "chapter-delta,neko-merge-1"
        MergeEditGate.refusal(switchOn = false, cachedCaps = "chapter-delta") shouldBe null
        MergeEditGate.refusal(cachedCaps = "chapter-delta,neko-merge-1") shouldBe null
        MergeEditGate.refusal(cachedCaps = "chapter-delta") shouldBe MergeEditRefusal.PARTNER_OLD
    }

    @Test
    fun `only a paired PC that is too old holds an edit back`() {
        val preferences = SyncPreferences(MutableTestPreferenceStore())
        fun refusal() = MergeEditGate.refusal(preferences, switchOn = true)
        refusal() shouldBe null
        preferences.syncService().set(SyncManager.SyncService.GOOGLE_DRIVE.value)
        refusal() shouldBe null
        preferences.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        preferences.clientHost().set("https://sync.example.org")
        refusal() shouldBe null
        preferences.clientHost().set("http://192.168.0.20:8282")
        preferences.paired.set(true)
        refusal() shouldBe MergeEditRefusal.PARTNER_OLD
        preferences.syncCaps().set("chapter-delta,neko-merge-1")
        refusal() shouldBe null
    }

    // ---- new with new --------------------------------------------------------------------------

    @Test
    fun `what goes up is one record per listing, no 6969, and the owner carries state, trackers and manifest`() {
        val full = stored(title(trackers = listOf(tracker(4f))), generation = 1)
        val up = MergeWire.outgoing(full, full, emptyMap())
        up.backupManga.map { it.url to it.favorite } shouldBe listOf("/owl" to true, "/fern" to false)
        sources(up) shouldNotContain MERGED_SOURCE_ID
        up.backupManga.all { it.mergedMangaReferences.isEmpty() } shouldBe true
        up.backupManga[0].tracking.single().lastChapterRead shouldBe 4f
        up.backupManga[1].tracking.shouldBeEmpty()
        val manifest = carriedManifest(MergeWire.record(up.backupManga[0]))!!
        manifest.native shouldBe true
        manifest.generation shouldBe 1L
    }

    @Test
    fun `a page turned in one listing sends that chapter and the whole manifest, with no listing missing from it`() {
        val full = stored(title(), generation = 1)
        val row = full.backupManga.first { it.url == "/fern" }
        val riding = Backup(backupManga = listOf(row.copy(chapters = row.chapters.filter { it.url == "/2" })))
        val delta = MergeWire.outgoing(full, riding, emptyMap())
        delta.backupManga.map { it.url } shouldBe listOf("/owl", "/fern")
        delta.backupManga.first { it.url == "/owl" }.chapters.shouldBeEmpty()
        delta.backupManga.first { it.url == "/fern" }.chapters.map { it.url } shouldBe listOf("/2")
        carriedManifest(MergeWire.record(delta.backupManga[0]))!!.title!!.origins.map { it.key to it.role } shouldBe
            listOf(owl to Role.primary, fern to Role.attached)
        // The other device keeps what the small upload did not name.
        val hub = Device(stored(title(), 1))
        hub.takes(delta)
        hub.title.release(owl, "/1").chapter["lastPageRead"] shouldBe JsonPrimitive(3L)
        hub.title.members() shouldBe listOf(owl, fern)
    }

    @Test
    fun `a change of the old merged title alone, such as a category, is sent`() {
        val full = stored(title(categories = listOf(2)), generation = 1)
        val riding = Backup(backupManga = full.backupManga.filter { it.source == MERGED_SOURCE_ID })
        val delta = MergeWire.outgoing(full, riding, emptyMap())
        delta.backupManga.single().let { it.url to it.categories } shouldBe ("/owl" to listOf(2L))
    }

    @Test
    fun `the other new device holds what the first holds, and the same answer twice changes nothing`() {
        val phone = Device(stored(title(trackers = listOf(tracker(4f))), 1), mapOf(owl to Known(1, null)))
        val other = Device(Backup())
        other.takes(phone.sends()).only().generation shouldBe 1L
        other.title.members() shouldBe listOf(owl, fern)
        other.title.release(fern, "/2").history!!["readDuration"] shouldBe JsonPrimitive(60L)
        other.title.trackers shouldBe listOf(tracker(4f))
        val once = other.title
        other.takes(phone.sends())
        other.title shouldBe once
    }

    @Test
    fun `a favourite, a category and a tracker changed on the other side arrive`() {
        val phone = Device(stored(title(trackers = listOf(tracker(4f))), 1))
        val there = title(ownVersion = 2, categories = listOf(3), favorite = false, trackers = listOf(tracker(9f)))
        val staged = phone.takes(native(there, 1))
        staged.backup.backupManga.first { it.url == "/owl" }.let { Triple(it.favorite, it.categories, it.tracking.single().lastChapterRead) } shouldBe
            Triple(false, listOf(3L), 9f)
        staged.only().title.conflicts.shouldBeEmpty()
    }

    @Test
    fun `an older copy of a title takes back neither its favourite nor its tracker`() {
        val phone = Device(stored(title(ownVersion = 5, trackers = listOf(tracker(9f))), 1))
        val staged = phone.takes(native(title(ownVersion = 2, favorite = false, trackers = listOf(tracker(4f))), 1))
        staged.backup.backupManga.first { it.url == "/owl" }.let { it.favorite to it.tracking.single().lastChapterRead } shouldBe (true to 9f)
    }

    @TestFactory
    fun `the 15 shared cases go through the native form and come back whole`() = cases { legacy ->
        val phone = MergeWire.outgoing(legacy, legacy, emptyMap())
        val stored = MergeWire.stage(phone, nothing())
        val before = convertMerges(tree(legacy))
        // What waits for an answer (G6) stays as it was read, its old merged title too.
        val waiting = before.quarantine.flatMap { it.records }.map(MergeWire::key) + before.retired.map(MergeWire::key)
        stored.backup.backupManga.filter { it.source == MERGED_SOURCE_ID }.map { OriginKey(it.source, it.url) }.sorted() shouldBe
            waiting.filter { it.source == MERGED_SOURCE_ID }.distinct().sorted()
        val back = convertMerges(tree(backup(stored.remembered.flatMap { oldRecords(it.title, 0) })))
        back.titles shouldBe before.titles.filter(MergeWire::isMerged)
        convertMerges(tree(stored.backup)).quarantine shouldBe before.quarantine
    }

    private fun tree(backup: Backup) = JsonObject(mapOf("backupManga" to JsonArray(MergeWire.records(backup))))

    private fun cases(test: (Backup) -> Unit): List<DynamicTest> {
        val folder = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/neko-merge/fixtures") }.first { it.isDirectory }
        val cases = folder.listFiles()!!.filter { it.isDirectory }.sorted()
        cases.size shouldBe 15
        return cases.map { case ->
            dynamicTest(case.name) {
                test(GZIPInputStream(File(case, "legacy.tachibk").inputStream()).use { ProtoBuf.decodeFromByteArray(Backup.serializer(), it.readBytes()) })
            }
        }
    }

    // ---- an old partner ------------------------------------------------------------------------

    @Test
    fun `the old form of a title this phone holds in the new one gives its reading and its tracker, nothing else`() {
        val phone = Device(stored(title(trackers = listOf(tracker(4f))), 1), mapOf(owl to Known(1, null)))
        val theirs = plainOld(
            title(
                own = listOf(release("/1", page = 9, bookmark = true, readAt = 900, duration = 30), release("/2", read = true)),
                trackers = listOf(tracker(8f)),
            ),
        ) { if (it.source == MERGED_SOURCE_ID) { it.favorite = false; it.version = 50 } }
        val staged = phone.takes(theirs)
        sources(staged.backup) shouldNotContain MERGED_SOURCE_ID
        val after = staged.only()
        after.generation shouldBe 1L
        after.title.release(owl, "/1").let { it.chapter["lastPageRead"] to it.history!!["lastRead"] } shouldBe (JsonPrimitive(9L) to JsonPrimitive(900L))
        after.title.release(owl, "/1").chapter["bookmark"] shouldBe JsonPrimitive(true)
        after.title.release(owl, "/2").chapter["read"] shouldBe JsonPrimitive(true)
        after.title.release(fern, "/2").chapter["lastPageRead"] shouldBe JsonPrimitive(7L)
        after.title.trackers.single()["lastChapterRead"] shouldBe JsonPrimitive(8f)
        // Taken out of the library there: kept for review, the title stays.
        after.title.state["favorite"] shouldBe JsonPrimitive(true)
        after.title.conflicts.map { it.field } shouldBe listOf("peer:favorite")
        after.title.review shouldBe listOf("peer")
    }

    @Test
    fun `one listing alone from an old partner gives its reading to the title it is in`() {
        val phone = Device(stored(title(), 1), mapOf(owl to Known(1, null)))
        val row = plainOld(title(other = listOf(release("/2", page = 11, readAt = 800, duration = 5)))).backupManga.filter { it.url == "/fern" }
        val after = phone.takes(Backup(backupManga = row)).only().title
        after.members() shouldBe listOf(owl, fern)
        after.release(fern, "/2").chapter["lastPageRead"] shouldBe JsonPrimitive(11L)
        after.release(fern, "/2").history!!.let { it["lastRead"] to it["readDuration"] } shouldBe (JsonPrimitive(800L) to JsonPrimitive(60L))
        // The main listing alone, not a favourite there because its parent was one, does not take the title out.
        val main = plainOld(title(own = listOf(release("/1", page = 5)))).backupManga.filter { it.source == 1L }
        phone.takes(Backup(backupManga = main)).only().title.state["favorite"] shouldBe JsonPrimitive(true)
        phone.title.release(owl, "/1").chapter["lastPageRead"] shouldBe JsonPrimitive(5L)
    }

    @Test
    fun `a merged title an old partner made of the same listings is kept for review and its tracker counts`() {
        val phone = Device(stored(title(trackers = listOf(tracker(4f))), 1), mapOf(owl to Known(1, null)))
        val theirs = plainOld(title(trackers = listOf(tracker(8f)))) { if (it.source == MERGED_SOURCE_ID) it.url = "/fern" }
        repeat(2) {
            val after = phone.takes(theirs)
            sources(after.backup) shouldNotContain MERGED_SOURCE_ID
            after.only().title.conflicts.filter { it.field == MergeWire.PEER_TITLE }.map { it.from } shouldBe listOf(OriginKey(MERGED_SOURCE_ID, "/fern"))
            after.only().title.trackers.single()["lastChapterRead"] shouldBe JsonPrimitive(8f)
        }
    }

    @Test
    fun `a merged title that is old on both sides goes to the store as it arrived`() {
        val phone = Device(plainOld(title()))
        val after = phone.takes(plainOld(title(own = listOf(release("/1", page = 6)), ownVersion = 4))).only()
        after.generation shouldBe 0L
        after.title.release(owl, "/1").chapter["lastPageRead"] shouldBe JsonPrimitive(6L)
        after.title.conflicts.shouldBeEmpty()
    }

    // ---- edits on both sides while offline -----------------------------------------------------

    @Test
    fun `what was read on two phones while offline is the same on both after two rounds, and none of it is lost`() {
        val start = title(own = listOf(release("/1", page = 3), release("/2"), release("/3")), trackers = listOf(tracker(4f)))
        val first = Device(stored(start), mapOf(owl to Known(1, null)))
        val hub = Device(Backup())
        val second = Device(Backup())
        round(first, hub)
        round(second, hub)
        first.edit(1) {
            it.copy(
                trackers = listOf(tracker(6f)),
                origins = listOf(
                    it.origins[0].copy(releases = listOf(release("/1", page = 9, readAt = 900, duration = 30, version = 3), release("/2", bookmark = true, version = 3), release("/3", read = true, version = 3))),
                    it.origins[1],
                ),
            )
        }
        second.edit(1) {
            it.copy(
                origins = listOf(
                    it.origins[0].copy(releases = listOf(release("/1", page = 4, bookmark = true, readAt = 400, duration = 120, version = 5), release("/2", page = 8, version = 5), release("/3", page = 2, version = 5))),
                    it.origins[1].copy(releases = listOf(release("/1", read = true, version = 4), release("/2", page = 7, readAt = 500, duration = 60))),
                ),
            )
        }
        repeat(2) {
            round(first, hub)
            round(second, hub)
        }
        for (device in listOf(first, second, hub)) {
            val one = device.title.release(owl, "/1")
            one.chapter.let { it["lastPageRead"] to it["bookmark"] } shouldBe (JsonPrimitive(9L) to JsonPrimitive(true))
            one.history!!.let { it["lastRead"] to it["readDuration"] } shouldBe (JsonPrimitive(900L) to JsonPrimitive(120L))
            device.title.release(owl, "/2").chapter.let { it["lastPageRead"] to it["bookmark"] } shouldBe (JsonPrimitive(8L) to JsonPrimitive(true))
            device.title.release(owl, "/3").chapter["read"] shouldBe JsonPrimitive(true)
            device.title.release(fern, "/1").chapter["read"] shouldBe JsonPrimitive(true)
            device.title.trackers.single()["lastChapterRead"] shouldBe JsonPrimitive(6f)
            device.title.members() shouldBe listOf(owl, fern)
        }
        first.title shouldBe second.title
    }

    @Test
    fun `a chapter marked as unread on the other side becomes unread when it was not touched here since the last sync`() {
        val here = title(own = listOf(release("/1", read = true, at = 100, version = 2)))
        val there = title(own = listOf(release("/1", at = 300, version = 3)))
        Device(stored(here, 1)).takes(native(there, 1), since = 200).only().title.release(owl, "/1").chapter["read"] shouldBe null
        // Read here after the last sync: the further place stays.
        Device(stored(here, 1)).takes(native(there, 1), since = 50).only().title.release(owl, "/1").chapter["read"] shouldBe JsonPrimitive(true)
    }

    // ---- the fences ----------------------------------------------------------------------------

    @Test
    fun `a newer attach is taken with its reading, and a listing it does not send keeps what is here`() {
        val phone = Device(stored(title(), 1), mapOf(owl to Known(1, null)))
        val there = title(kite = kiteOrigin(release("/1", page = 2)))
        val answer = native(there, 2).let { it.copy(backupManga = it.backupManga.filter { row -> row.url != "/fern" }) }
        val after = phone.takes(answer).only()
        after.generation shouldBe 2L
        after.title.members() shouldBe listOf(owl, fern, kite)
        after.title.release(kite, "/1").chapter["lastPageRead"] shouldBe JsonPrimitive(2L)
        after.title.release(fern, "/2").chapter["lastPageRead"] shouldBe JsonPrimitive(7L)
    }

    @Test
    fun `a stale full state does not attach again what was detached here, and its reading counts`() {
        val phone = Device(stored(title(otherRole = Role.detached, other = emptyList())), mapOf(owl to Known(3, null)))
        val stale = native(title(own = listOf(release("/1", page = 2, read = true, readAt = 100))), 1)
        val after = phone.takes(stale).only()
        after.generation shouldBe 3L
        after.title.members() shouldBe listOf(owl)
        after.title.release(owl, "/1").chapter.let { it["read"] to it["lastPageRead"] } shouldBe (JsonPrimitive(true) to JsonPrimitive(2L))
        after.title.release(fern, "/2").chapter["lastPageRead"] shouldBe JsonPrimitive(7L)
    }

    @Test
    fun `a title taken apart here is not put together by an older state, and its listings keep their place in the library`() {
        val own = backup(listOf(header(owl, favorite = true), header(fern, favorite = true)))
        val phone = MergeWire.held(own, mapOf(owl to Known(4, null)))
        val staged = MergeWire.stage(native(title(), 2), phone)
        staged.remembered.shouldBeEmpty()
        sources(staged.backup) shouldNotContain MERGED_SOURCE_ID
        staged.backup.backupManga.map { it.url to it.favorite } shouldBe listOf("/owl" to true, "/fern" to true)
        chapter(staged.backup, fern, "/2").lastPageRead shouldBe 7L
    }

    @Test
    fun `two different edits at the same generation end the same on both phones and the other is kept`() {
        val first = Device(stored(title(kite = kiteOrigin(release("/1", page = 2)))), mapOf(owl to Known(2, null)))
        val second = Device(stored(title(otherRole = Role.detached)), mapOf(owl to Known(2, null)))
        val fromFirst = first.sends()
        val fromSecond = second.sends()
        first.takes(fromSecond)
        second.takes(fromFirst)
        MergeWire.topology(first.title) shouldBe MergeWire.topology(second.title)
        for (device in listOf(first, second)) {
            device.title.conflicts.map { it.field } shouldBe listOf(MergeWire.PEER_TITLE)
            device.title.review shouldBe listOf("peer")
        }
    }

    @Test
    fun `when the hub already decided such a tie, the phone follows it whichever text is larger`() {
        val attached = title(kite = kiteOrigin(release("/1")))
        val detached = title(otherRole = Role.detached)
        for ((mine, theirs) in listOf(attached to detached, detached to attached)) {
            val lost = dev.errnolink.tsuzuki.data.merge.graph.Conflict(
                MergeWire.PEER_TITLE,
                owl,
                lost = dev.errnolink.tsuzuki.data.merge.graph.GraphJson.encodeToJsonElement(GraphTitle.serializer(), mine),
            )
            val phone = Device(stored(mine), mapOf(owl to Known(2, null)))
            phone.takes(native(theirs.copy(conflicts = listOf(lost), review = listOf("peer")), 2))
            phone.title.members() shouldBe theirs.members()
        }
    }

    @Test
    fun `a hub that starts over, or another one, gets everything again and nothing here goes back`() {
        val phone = Device(stored(title(), 1), mapOf(owl to Known(3, null)))
        val before = phone.title
        // Paired again: the new hub knows nothing, then holds an old backup of the same library.
        round(phone, Device(Backup()))
        phone.title shouldBe before
        val hub = Device(plainOld(title(own = listOf(release("/1", page = 1)), other = emptyList())))
        round(phone, hub)
        phone.title.members() shouldBe listOf(owl, fern)
        phone.title.release(owl, "/1").chapter["lastPageRead"] shouldBe JsonPrimitive(3L)
        hub.title.release(fern, "/2").chapter["lastPageRead"] shouldBe JsonPrimitive(7L)
    }

    @Test
    fun `an edit made while a sync runs keeps its higher generation, and a damaged file holds nothing`(@TempDir folder: File) {
        val file = File(folder, "merge_fences")
        MergeFences(file).remember(listOf(Arrived(title(), 2)))
        MergeFences(file).load().getValue(owl).let { it.generation to it.title!!.members() } shouldBe (2L to listOf(owl, fern))
        MergeFences(file).bump(owl) shouldBe 3L
        MergeFences(file).remember(listOf(Arrived(title(), 2)))
        MergeFences(file).load().getValue(owl) shouldBe Known(3, null)
        file.writeText("{")
        MergeFences(file).load() shouldBe emptyMap()
    }

    // ---- files ---------------------------------------------------------------------------------

    @Test
    fun `a listing detached here stays detached after an older file, on both sides of the merge`() {
        val here = title(otherRole = Role.detached, own = listOf(release("/1", page = 3)))
        val known = MergeWire.held(stored(here), mapOf(owl to Known(2, null)))
        val both = MergeWire.align(stored(here), stored(title(own = listOf(release("/1", page = 8, readAt = 70, duration = 7)))), known)
        for (side in listOf(both.local, both.remote)) {
            val read = MergeWire.titles(side).single()
            read.generation shouldBe 2L
            read.title.members() shouldBe listOf(owl)
            read.title.conflicts.shouldBeEmpty()
            read.title.release(owl, "/1").history!!["lastRead"] shouldBe JsonPrimitive(70L)
        }
        // Each side keeps its own chapters: the ordinary merge knows which of them changed last.
        chapter(both.local, owl, "/1").lastPageRead shouldBe 3L
        chapter(both.remote, owl, "/1").lastPageRead shouldBe 8L
    }

    @Test
    fun `a file keeps the old form and gets the generation, and an old library in it is not touched`() {
        val known = MergeWire.held(stored(title()), mapOf(owl to Known(2, null)))
        val file = MergeWire.legacy(stored(title()), known)
        sources(file).sorted() shouldBe listOf(1L, 2L, MERGED_SOURCE_ID)
        MergeWire.titles(file).single().generation shouldBe 2L
        val old = plainOld(title())
        (MergeWire.legacy(old, MergeWire.held(old, emptyMap())) === old) shouldBe true
        val both = MergeWire.align(old, plainOld(title()), MergeWire.held(old, emptyMap()))
        (both.local === old) shouldBe true
    }

    @Test
    fun `categories of a file are read by name, and one this phone lacks comes with its title`() {
        val here = stored(title(categories = listOf(1)), 1).copy(backupCategories = listOf(BackupCategory("Reading", 1)))
        val there = stored(title(categories = listOf(1, 2), ownVersion = 9), 1)
            .copy(backupCategories = listOf(BackupCategory("Later", 1), BackupCategory("Reading", 2)))
        val both = MergeWire.align(here, there, MergeWire.held(here, emptyMap()))
        val names = both.local.backupCategories.associate { it.order to it.name }
        both.local.backupManga.first { it.source == MERGED_SOURCE_ID }.categories.map { names[it] }.toSet() shouldBe setOf("Later", "Reading")
    }

    @Test
    fun `an older legacy partner does not undo a category changed here, while a newer one updates it`() {
        val local = title(ownVersion = 5, categories = listOf(2), trackers = listOf(tracker(6f)))
        val here = stored(local, 1).copy(backupCategories = listOf(BackupCategory("Reading", 1), BackupCategory("Weekend", 2)))
        val olderLegacy = plainOld(title(ownVersion = 3, categories = listOf(1), other = listOf(release("/2", page = 12)), trackers = listOf(tracker(4f)))) {
            if (it.source == MERGED_SOURCE_ID) it.version = 3
        }.copy(backupCategories = here.backupCategories)
        val aligned = MergeWire.align(here, olderLegacy, MergeWire.held(here, mapOf(owl to Known(1, null))))
        aligned.local.backupManga.single { it.source == MERGED_SOURCE_ID }.categories shouldBe listOf(2L)
        aligned.local.backupManga.single { it.source == MERGED_SOURCE_ID }.tracking.single().lastChapterRead shouldBe 6f
        chapter(aligned.remote, fern, "/2").lastPageRead shouldBe 12L

        val newerLegacy = plainOld(title(ownVersion = 7, categories = listOf(1), trackers = listOf(tracker(9f)))) {
            if (it.source == MERGED_SOURCE_ID) it.version = 7
        }.copy(backupCategories = here.backupCategories)
        val updated = MergeWire.align(here, newerLegacy, MergeWire.held(here, mapOf(owl to Known(1, null))))
        updated.local.backupManga.single { it.source == MERGED_SOURCE_ID }.categories shouldBe listOf(1L)
        updated.local.backupManga.single { it.source == MERGED_SOURCE_ID }.tracking.single().lastChapterRead shouldBe 9f
    }

    @Test
    fun `a title that is not merged passes as the object it is`() {
        val alone = MergeWire.manga(header(kite))
        val staged = MergeWire.stage(Backup(backupManga = native(title(), 1).backupManga + alone), nothing())
        staged.backup.backupManga.any { it === alone } shouldBe true
        staged.backup.backupManga.map { it.url } shouldContain "/owl"
    }
}
