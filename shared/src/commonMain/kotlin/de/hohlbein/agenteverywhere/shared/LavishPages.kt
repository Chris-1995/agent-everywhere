package de.hohlbein.agenteverywhere.shared

/** One Lavish page button attached to an agent message. */
data class MessagePageButton(
    val url: String,
    val title: String = "",
)

const val LAVISH_PAGE_FALLBACK_TITLE = "Lavish page"

/** Chat width from which page buttons sit beside the message instead of below it. */
const val LAVISH_BUTTONS_BESIDE_MIN_WIDTH_DP = 600f

enum class LavishButtonPlacement { Below, Beside }

fun lavishButtonPlacement(widthDp: Float): LavishButtonPlacement =
    if (widthDp >= LAVISH_BUTTONS_BESIDE_MIN_WIDTH_DP) {
        LavishButtonPlacement.Beside
    } else {
        LavishButtonPlacement.Below
    }

/** Page buttons stay inactive while the VPN or the bridge is unavailable. */
fun lavishButtonsEnabled(vpnConnected: Boolean, bridgeOffline: Boolean): Boolean =
    vpnConnected && !bridgeOffline

private val LAVISH_URL_PATTERN =
    Regex("""[hH][tT][tT][pP][sS]?://[^\s<>()\[\]{}"'`*_~]*:4387/session/[^\s<>()\[\]{}"'`*_~]+""")
private val LAVISH_URL_VALID =
    Regex("^[hH][tT][tT][pP][sS]?://[^\\s/]+:4387/session/[A-Za-z0-9-]+/?(?:[?#].*)?$")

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

/**
 * Lavish page buttons per message, aligned with [messages]. Only agent messages carry
 * buttons: URLs found in the message text (or the bridge `page` field) attach there in
 * order, and pages without a URL in any message fall back to the next agent message
 * after their registration time. Titles come from the session page list so updates
 * change the button label and target.
 */
fun messagePageButtons(
    messages: List<Message>,
    pages: List<SessionPage>,
): List<List<MessagePageButton>> {
    val titles = pages.associate { it.url to it.title.trim() }
    val result = MutableList(messages.size) { mutableListOf<MessagePageButton>() }
    val referenced = mutableSetOf<String>()

    messages.forEachIndexed { index, message ->
        if (message.role != "assistant") return@forEachIndexed
        val urls = linkedSetOf<String>()
        urls.addAll(extractLavishUrls(message.text))
        message.page?.trim()?.takeIf { it.isNotEmpty() }?.let { page ->
            if (isLavishUrl(page)) urls.add(page)
        }
        if (urls.isEmpty()) return@forEachIndexed
        urls.forEach { url ->
            referenced.add(url)
            result[index].add(
                MessagePageButton(
                    url = url,
                    title = titles[url].orEmpty().ifBlank { LAVISH_PAGE_FALLBACK_TITLE },
                ),
            )
        }
    }

    // Pages without an explicit mention go before explicit buttons on the same
    // message, so the last button stays the page the message names.
    val fallbackByIndex = mutableMapOf<Int, MutableList<MessagePageButton>>()
    pages.forEach { page ->
        if (page.url in referenced || !isLavishUrl(page.url)) return@forEach
        val index = messages.indexOfFirst { it.role == "assistant" && it.time >= page.updated }
        if (index < 0) return@forEach
        referenced.add(page.url)
        fallbackByIndex.getOrPut(index) { mutableListOf() }.add(
            MessagePageButton(
                url = page.url,
                title = page.title.trim().ifBlank { LAVISH_PAGE_FALLBACK_TITLE },
            ),
        )
    }
    fallbackByIndex.forEach { (index, buttons) -> result[index].addAll(0, buttons) }
    return result
}
