package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.runtime.Immutable

/** What the status chip can say, the most urgent first. Updates and syncing speak from the gap above the page; see [PullNote]. */
internal enum class StatusKind(val running: Boolean = false) {
    Restoring(running = true),
    Downloading,
    Indexing(running = true),
    Paused,
    Incognito,
    DownloadedOnly,
}

@Immutable
internal data class StatusNote(
    val kind: StatusKind,
    /** Null while nobody knows. */
    val progress: Float? = null,
    /** Chapters in the queue. */
    val count: Int = 0,
)

/** Everything the chip is chosen from. */
internal data class StatusFacts(
    val restoring: Boolean = false,
    val restored: Float? = null,
    val downloads: Int = 0,
    val downloading: Boolean = false,
    val indexing: Boolean = false,
    val incognito: Boolean = false,
    val downloadedOnly: Boolean = false,
)

/** The one thing worth saying now, or null. [running] leaves out what has only just begun. */
internal fun statusNote(facts: StatusFacts, running: Boolean = true): StatusNote? = when {
    running && facts.restoring -> StatusNote(StatusKind.Restoring, facts.restored)
    facts.downloads > 0 && facts.downloading -> StatusNote(StatusKind.Downloading, count = facts.downloads)
    running && facts.indexing -> StatusNote(StatusKind.Indexing)
    facts.downloads > 0 -> StatusNote(StatusKind.Paused, count = facts.downloads)
    facts.incognito -> StatusNote(StatusKind.Incognito)
    facts.downloadedOnly -> StatusNote(StatusKind.DownloadedOnly)
    else -> null
}

private val Private = listOf(
    Regex("""\w+://\S+"""),
    // Numbered addresses, with or without a port.
    Regex("""/?\[?[0-9a-fA-F]*(?:[.:]+[0-9a-fA-F]+){3,}]?(?::\d+)?"""),
    Regex(""""[^"]*""""),
    // Long enough to be a key.
    Regex("""[\w-]{24,}"""),
)

/** The error of a sync as it may stand on the screen: without address, key or name of a class. Null when nothing is left to say. */
internal fun syncReason(raw: String): String? {
    val line = raw.lineSequence().firstOrNull()?.trim().orEmpty()
    // An answer of the server or a wrapped error, not a sentence.
    if (line.any { it in "{<" } || Regex("""\w+(Exception|Error)\b""").containsMatchIn(line)) return null
    val plain = Private.fold(line) { text, part -> text.replace(part, "") }.replace(Regex("""\s+"""), " ")
        .trim(' ', ':', ',', '-').removeSuffix(" to").removeSuffix(" at").removeSuffix(" from")
    return plain.takeIf { it.length > 3 }?.take(140)
}
