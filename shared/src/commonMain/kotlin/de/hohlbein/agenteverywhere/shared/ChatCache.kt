package de.hohlbein.agenteverywhere.shared

/** Persistent messages and bridge hash for one chat. */
data class ChatCache(
    val hash: String? = null,
    val messages: List<Message> = emptyList(),
)

/** Result of comparing a cached hash with the bridge before fetching history. */
data class HistoryUpdate(
    val changed: Boolean,
    val hash: String? = null,
    val messages: List<Message> = emptyList(),
    val reset: Boolean = false,
)

interface ChatCacheStore {
    fun load(sessionId: String): ChatCache?

    fun save(sessionId: String, cache: ChatCache)

    fun remove(sessionId: String)
}

/**
 * Identity used to match a cached message with its bridge counterpart.
 * Role and time stay stable when text or agent metadata changes.
 */
fun messageKey(message: Message): String = "${message.role}|${message.time}"

/** Cached older pages plus incoming messages; the overlapping tail is authoritative. */
fun mergeChatMessages(cached: List<Message>, incoming: List<Message>): List<Message> {
    if (incoming.isEmpty()) return cached
    val maxOverlap = minOf(cached.size, incoming.size)
    for (overlap in maxOverlap downTo 1) {
        val cachedStart = cached.size - overlap
        for (incomingStart in 0..(incoming.size - overlap)) {
            val matches = (0 until overlap).all { offset ->
                messagesMatch(cached[cachedStart + offset], incoming[incomingStart + offset])
            }
            if (matches) return cached.take(cachedStart) + incoming
        }
    }
    return cached + incoming
}

/** Same turn; an assistant turn may also continue and replace its cached partial answer. */
private fun messagesMatch(cached: Message, incoming: Message): Boolean =
    messageKey(cached) == messageKey(incoming) ||
        (cached.role == "assistant" &&
            incoming.role == "assistant" &&
            cached.text.isNotBlank() &&
            cached.time <= incoming.time &&
            incoming.text.startsWith(cached.text))
