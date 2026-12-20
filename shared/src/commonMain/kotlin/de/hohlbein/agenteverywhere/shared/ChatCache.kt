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

/** Identity used to merge cached messages with a fresh bridge window without duplicates. */
fun messageKey(message: Message): String =
    "${message.role}|${message.time}|${message.agent.orEmpty()}|${message.text}"

/** Cached older pages plus incoming messages; incoming messages win for the same key. */
fun mergeChatMessages(cached: List<Message>, incoming: List<Message>): List<Message> {
    if (incoming.isEmpty()) return cached
    val incomingKeys = incoming.map(::messageKey).toSet()
    val merged = LinkedHashMap<String, Message>()
    for (message in cached) {
        if (messageKey(message) in incomingKeys) continue
        merged[messageKey(message)] = message
    }
    for (message in incoming) {
        val key = messageKey(message)
        merged.remove(key)
        merged[key] = message
    }
    return merged.values.toList()
}
