package de.hohlbein.agenteverywhere.shared

/**
 * Wire-format rules shared with the Python bridge.
 *
 * The Lavish review URL rules live here once; [LavishPages] and the message
 * button mapping delegate to them. JSON encode/decode for the wire models lives
 * in [BridgeProtocolCodec]. Fixtures in `fixtures/bridge/` are read by both the
 * Python tests and the Kotlin tests.
 */
object BridgeProtocol {
    private val LAVISH_URL_PATTERN =
        Regex("""[hH][tT][tT][pP][sS]?://[^\s<>()\[\]{}"'`*_~]*:4387/session/[^\s<>()\[\]{}"'`*_~]+""")
    private val LAVISH_URL_VALID =
        Regex("^[hH][tT][tT][pP][sS]?://[^\\s/]+:4387/session/[A-Za-z0-9-]+/?(?:[?#]\\S*)?$")

    /** True for an http(s) review URL on the Lavish port with a session key. */
    fun isLavishUrl(url: String): Boolean = LAVISH_URL_VALID.matches(url)

    /** Lavish review URLs in text, oldest occurrence first, unique (same rules as the bridge). */
    fun extractLavishUrls(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val urls = mutableListOf<String>()
        for (match in LAVISH_URL_PATTERN.findAll(text)) {
            val url = match.value.trimEnd('.', ',', ';', ':', '!', '?')
            if (!isLavishUrl(url)) continue
            urls.remove(url)
            urls.add(url)
        }
        return urls
    }

    /** Latest Lavish review URL in text, or null when there is none. */
    fun messagePage(text: String): String? = extractLavishUrls(text).lastOrNull()
}

/** Top-level aliases kept for callers that use the bridge names directly. */
fun isLavishUrl(url: String): Boolean = BridgeProtocol.isLavishUrl(url)

fun extractLavishUrls(text: String): List<String> = BridgeProtocol.extractLavishUrls(text)

fun messagePage(text: String): String? = BridgeProtocol.messagePage(text)
