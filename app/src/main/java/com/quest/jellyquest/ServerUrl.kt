package com.quest.jellyquest

private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
private val WEB_PATH = Regex("""/web(/.*)?$""", RegexOption.IGNORE_CASE)

/**
 * Turns what was typed in the server address field into a Jellyfin base URL, or null when
 * it cannot be one. Forgiving about the usual slips:
 *  - no scheme: a local address (IP, port, localhost, .local) is taken as http, anything
 *    else as https;
 *  - a trailing slash is dropped;
 *  - an address copied from the browser (".../web/index.html#/home") loses its web path.
 */
fun normalizeServerUrl(input: String): String? {
    var text = input.trim()
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    if (!text.contains("://")) {
        val authority = text.substringBefore('/')
        val host = authority.substringBefore(':')
        val local = host.equals("localhost", ignoreCase = true) || host.endsWith(".local", ignoreCase = true) ||
            IPV4.matches(host) || authority.contains(':')
        text = (if (local) "http://" else "https://") + text
    }
    val scheme = text.substringBefore("://").lowercase()
    if (scheme != "http" && scheme != "https") return null
    var rest = text.substringAfter("://").substringBefore('#').substringBefore('?')
    if (rest.isEmpty() || rest.startsWith("/")) return null
    rest = rest.replace(WEB_PATH, "").trimEnd('/')
    if (rest.isEmpty()) return null
    return "$scheme://$rest"
}
