package dev.errnolink.tsuzuki.sync

import java.net.URI
import java.net.URLDecoder
import java.net.URISyntaxException

/**
 * A PC hub pairing request decoded from a `tsuzuki://pair` link.
 *
 * @param host http(s) base URL of the SyncYomi hub, without a trailing slash.
 * @param key SyncYomi API key.
 * @param name display name of the PC, when the link carried one.
 */
data class PairRequest(
    val host: String,
    val key: String,
    val name: String?,
)

/**
 * Parses the pair link the Windows hub shows for QR pairing:
 * `tsuzuki://pair?host=<url-encoded http://ip:port>&key=<key>&name=<url-encoded PC name>`.
 *
 * Only that scheme and link host are accepted. The `host` parameter must be an
 * http or https URL with a hostname (any trailing slash is stripped), the `key`
 * must be non-empty, and `name` is optional. Anything else returns null.
 */
fun parsePairLink(raw: String): PairRequest? {
    val link = try {
        URI(raw.trim())
    } catch (_: URISyntaxException) {
        return null
    }
    if (!link.scheme.equals("tsuzuki", ignoreCase = true)) return null
    if (!link.host.equals("pair", ignoreCase = true)) return null

    var hostParam: String? = null
    var keyParam: String? = null
    var nameParam: String? = null
    for (entry in link.rawQuery?.split('&') ?: return null) {
        if (entry.isEmpty()) continue
        val equals = entry.indexOf('=')
        val name = if (equals < 0) entry else entry.substring(0, equals)
        val value = percentDecode(if (equals < 0) "" else entry.substring(equals + 1)) ?: return null
        when (name) {
            "host" -> hostParam = value
            "key" -> keyParam = value
            "name" -> nameParam = value
        }
    }

    val key = keyParam?.takeIf { it.isNotEmpty() } ?: return null
    val host = normalizeHubHost(hostParam ?: return null) ?: return null
    return PairRequest(
        host = host,
        key = key,
        name = nameParam?.takeIf { it.isNotEmpty() },
    )
}

data class PairPromptDetails(
    val title: String,
    val address: String,
    val body: String,
    val replaceWarning: String?,
    val publicWarning: String?,
)

fun buildPairPromptDetails(
    request: PairRequest,
    existingHost: String?,
    existingName: String?,
): PairPromptDetails {
    val label = request.name?.takeIf { it.isNotBlank() } ?: "this PC"
    val previousHost = existingHost?.trim()?.takeIf { it.isNotEmpty() }
    val previousLabel = existingName?.trim()?.takeIf { it.isNotEmpty() }
    val replaceWarning = previousHost?.let { host ->
        val current = if (previousLabel != null) "$previousLabel ($host)" else host
        "This will replace your current sync server: $current."
    }
    val publicWarning = if (isPrivateOrTailscaleHost(request.host)) {
        null
    } else {
        "This address is on the public internet, not a local network or Tailscale. Your library and reading progress will be sent to it."
    }
    return PairPromptDetails(
        title = "Pair with $label?",
        address = request.host,
        body = "Your library and reading progress will stay in sync with this PC.",
        replaceWarning = replaceWarning,
        publicWarning = publicWarning,
    )
}

fun isPrivateOrTailscaleHost(hostUrl: String): Boolean {
    val host = try {
        URI(hostUrl).host?.lowercase()?.trim('[', ']')
    } catch (_: URISyntaxException) {
        null
    } ?: return false
    if (host.isEmpty()) return false
    if (host == "localhost" || host == "::1") return true
    if (host.endsWith(".ts.net") || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) {
        return true
    }
    if ('.' !in host && ':' !in host) return true
    val ipv4 = parseIpv4(host)
    if (ipv4 != null) return isPrivateOrTailscaleIpv4(ipv4)
    if (':' in host) return isPrivateOrTailscaleIpv6(host)
    return false
}

private fun parseIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val bytes = IntArray(4)
    for (i in parts.indices) {
        val part = parts[i]
        if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        bytes[i] = value
    }
    return bytes
}

private fun isPrivateOrTailscaleIpv4(b: IntArray): Boolean {
    val a = b[0]
    val c = b[1]
    return a == 10 ||
        a == 127 ||
        (a == 100 && c in 64..127) ||
        (a == 169 && c == 254) ||
        (a == 172 && c in 16..31) ||
        (a == 192 && c == 168)
}

private fun isPrivateOrTailscaleIpv6(raw: String): Boolean {
    val mapped = raw.substringAfterLast(':')
    if (raw.startsWith("::ffff:")) {
        val v4 = parseIpv4(mapped)
        if (v4 != null) return isPrivateOrTailscaleIpv4(v4)
    }
    if (raw.contains('.')) return false
    val first = raw.substringBefore(':')
    if (first.isEmpty()) return raw == "::1"
    if (first.length > 4 || !first.all { it in '0'..'9' || it in 'a'..'f' }) return false
    val value = first.toInt(16)
    return (value and 0xfe00) == 0xfc00 || (value and 0xffc0) == 0xfe80
}

private fun normalizeHubHost(raw: String): String? {
    val trimmed = raw.trim()
    val url = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!url.scheme.equals("http", ignoreCase = true) && !url.scheme.equals("https", ignoreCase = true)) return null
    if (url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null) return null
    if (url.host.isNullOrEmpty()) return null
    return trimmed.trimEnd('/')
}

// The link is emitted with %XX encoding; '+' is kept literal because API keys
// may contain it (URLDecoder alone would read it as a space).
private fun percentDecode(value: String): String? {
    if ('%' !in value) return value
    return try {
        // The overload that takes a Charset only exists from Android 13 on.
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        null
    }
}
