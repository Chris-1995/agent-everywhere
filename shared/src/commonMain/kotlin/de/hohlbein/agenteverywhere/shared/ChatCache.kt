package de.hohlbein.agenteverywhere.shared

/** Persistent messages, bridge hash and older-page state for one chat. */
data class ChatCache(
    val hash: String? = null,
    val messages: List<Message> = emptyList(),
    val olderNext: String? = null,
    val olderCursorKnown: Boolean = false,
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

/**
 * Identity used to match a cached message with its bridge counterpart.
 * Role and time stay stable when text or agent metadata changes.
 */
fun messageKey(message: Message): String = "${message.role}|${message.time}"

/** Unmatched messages before the loaded window and after it. */
data class OlderSplit(
    val older: List<Message>,
    val newer: List<Message>,
)

/**
 * Splits a bridge page window (oldest first) around the loaded messages.
 * Overlapping entries are dropped, unmatched entries before the overlap are
 * older and unmatched entries after it are newer. Without any overlap the
 * message times tell which side of the window the page lies on.
 */
fun splitOlderMessages(existing: List<Message>, window: List<Message>): OlderSplit {
    val existingCounts = existing.groupingBy { messageKey(it) }.eachCount().toMutableMap()
    val older = mutableListOf<Message>()
    val newer = mutableListOf<Message>()
    var matched = false
    for (message in window) {
        if (message.text.isBlank()) continue
        val key = messageKey(message)
        val count = existingCounts[key] ?: 0
        if (count > 0) {
            existingCounts[key] = count - 1
            matched = true
        } else if (matched) {
            newer += message
        } else {
            older += message
        }
    }
    if (matched || older.isEmpty() || existing.isEmpty()) return OlderSplit(older, newer)
    val windowNewest = older.last().time
    val windowOldest = older.first().time
    return when {
        windowNewest <= existing.first().time -> OlderSplit(older, emptyList())
        windowOldest >= existing.last().time -> OlderSplit(emptyList(), older)
        else -> OlderSplit(older, emptyList())
    }
}

/**
 * Prepends an older page (oldest first) to the already loaded messages.
 * Both sides are oldest first; existing entries stay authoritative.
 */
fun mergeOlderMessages(existing: List<Message>, older: List<Message>): List<Message> {
    if (older.isEmpty()) return existing
    val existingCounts = existing.groupingBy { messageKey(it) }.eachCount().toMutableMap()
    val seenOlder = mutableSetOf<String>()
    val prefix = buildList {
        for (message in older) {
            if (message.text.isBlank()) continue
            val key = messageKey(message)
            val count = existingCounts[key] ?: 0
            if (count > 0) {
                existingCounts[key] = count - 1
                continue
            }
            if (seenOlder.add(key)) add(message)
        }
    }
    return prefix + existing
}

/** Cached older pages plus incoming messages; the overlapping tail is authoritative. */
fun mergeChatMessages(cached: List<Message>, incoming: List<Message>): List<Message> {
    if (incoming.isEmpty()) return cached
    val maxOverlap = minOf(cached.size, incoming.size)
    for (overlap in maxOverlap downTo 1) {
        val cachedStart = cached.size - overlap
        for (incomingStart in 0..(incoming.size - overlap)) {
            var matches = true
            for (offset in 0 until overlap) {
                // A continued partial answer may only extend the cached tail as a
                // whole turn, or follow elements inside this overlap that matched.
                val continuation = offset > 0 ||
                    (cachedStart == cached.size - 1 && incomingStart == 0)
                if (!messagesMatch(
                        cached[cachedStart + offset],
                        incoming[incomingStart + offset],
                        continuation,
                    )
                ) {
                    matches = false
                    break
                }
            }
            if (matches) {
                return dropDuplicates(
                    cached.take(cachedStart),
                    incoming.take(incomingStart),
                ) + incoming
            }
        }
    }
    return dropDuplicates(cached, incoming) + incoming
}

/** Drops cached entries that the authoritative incoming tail repeats. */
private fun dropDuplicates(cached: List<Message>, incoming: List<Message>): List<Message> {
    if (cached.isEmpty() || incoming.isEmpty()) return cached
    val remaining = incoming.groupingBy { messageKey(it) }.eachCount().toMutableMap()
    return cached.filter { message ->
        val key = messageKey(message)
        val count = remaining[key] ?: 0
        if (count > 0) {
            remaining[key] = count - 1
            false
        } else {
            true
        }
    }
}

/** Same turn; an assistant turn may also continue and replace its cached partial answer. */
private fun messagesMatch(cached: Message, incoming: Message, continuation: Boolean): Boolean =
    messageKey(cached) == messageKey(incoming) ||
        (continuation &&
            cached.role == "assistant" &&
            incoming.role == "assistant" &&
            cached.text.isNotBlank() &&
            cached.time <= incoming.time &&
            incoming.text.startsWith(cached.text))
