package dev.errnolink.tsuzuki.system

import okio.buffer
import okio.source
import java.io.InputStream

private val javaFrame = Regex(
    """at [\w$]+(?:\.[\w$]+)*\.(?:[\w$]+|<init>|<clinit>)\((?:Native [Mm]ethod|Unknown Source|[\w$.-]+(?::\d+)?)\)""",
)

internal fun mainThreadStack(trace: InputStream, pid: Int): String? {
    val source = trace.source().buffer()
    var inProcess = true
    var main = false
    val frames = StringBuilder()
    var count = 0
    var remaining = 256L * 1024
    while (remaining > 0 && count < 64) {
        val limit = minOf(remaining, 8192)
        val newline = source.indexOf('\n'.code.toByte(), 0, limit)
        if (newline == -1L && (source.buffer.size == 0L || source.buffer.size >= limit)) break
        val bytes = if (newline == -1L) source.buffer.size else newline + 1
        val line = source.readUtf8(bytes)
        remaining -= bytes
        val trimmed = line.trim()
        if (main) {
            if (trimmed.isEmpty() || trimmed.startsWith('"') || trimmed.startsWith("-----")) break
            if (trimmed.length <= 512 && javaFrame.matches(trimmed)) {
                if (count++ > 0) frames.append('\n')
                frames.append(trimmed)
            }
        } else if (trimmed.startsWith("----- pid ")) {
            inProcess = trimmed.substringAfter("----- pid ").substringBefore(' ').toIntOrNull() == pid
        } else if (inProcess && trimmed.startsWith("\"main\" ")) {
            main = true
        }
    }
    return frames.toString().ifEmpty { null }
}
