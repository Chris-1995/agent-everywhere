package de.hohlbein.agenteverywhere.shared

/** Persistent messages, bridge hash and older-page state for one chat. */
data class ChatCache(
    val hash: String? = null,
    val messages: List<Message> = emptyList(),
    val olderNext: String? = null,
    val olderExhausted: Boolean = false,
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

