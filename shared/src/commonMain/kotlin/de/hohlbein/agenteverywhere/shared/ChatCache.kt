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
        val matches = (0 until overlap).all { index ->
            messageKey(cached[cached.size - overlap + index]) == messageKey(incoming[index])
        }
        if (matches) return cached.dropLast(overlap) + incoming
    }
    return cached + incoming
}
