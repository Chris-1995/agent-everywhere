package de.hohlbein.agenteverywhere.shared

data class SyncResult(val messages: List<Message>, val cache: ChatCache)

/** Delta/reset merge rules for one chat's history window. */
object HistorySync {
    fun apply(update: HistoryUpdate, cache: ChatCache): SyncResult {
        val incoming = update.messages.filter { it.text.isNotBlank() }
        val cleared = update.reset && incoming.isEmpty()
        val messages = when {
            cleared -> emptyList()
            update.changed -> mergeChatMessages(cache.messages, incoming)
            else -> cache.messages
        }
        return SyncResult(
            messages = messages,
            cache = cache.copy(
                hash = update.hash ?: cache.hash,
                messages = messages,
                olderNext = if (cleared) null else cache.olderNext,
                olderExhausted = if (cleared) true else cache.olderExhausted,
            ),
        )
    }

    /** Drops the boundary messages an older raw page repeats from the accumulated window. */
    fun newPageMessages(page: List<Message>, accumulated: List<Message>): List<Message> {
        val messages = page.filter { it.text.isNotBlank() }
        val maxOverlap = minOf(messages.size, accumulated.size)
        for (overlap in maxOverlap downTo 1) {
            val start = messages.size - overlap
            if ((0 until overlap).all { messages[start + it] == accumulated[it] }) {
                return messages.dropLast(overlap)
            }
        }
        return messages
    }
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
 * Same turn across bridge windows. Assistant text may be replaced by a newer
 * version at the same role/time; user text never changes, so a user message
 * with another text at a replaying timestamp is a distinct turn.
 */
private fun sameTurn(a: Message, b: Message): Boolean {
    if (messageKey(a) == messageKey(b)) return a.role == "assistant" || a.text == b.text
    return provisionalMatch(a, b) || provisionalMatch(b, a)
}

/** A sent user message matches its delivered history message once its time changes. */
private fun provisionalMatch(cached: Message, incoming: Message): Boolean =
    cached.provisional && cached.role == "user" && incoming.role == "user" &&
        cached.text == incoming.text && cached.time <= incoming.time

/**
 * Splits a bridge page window (oldest first) around the loaded messages.
 * The contiguous overlap is dropped, unmatched entries before it are older and
 * unmatched entries after it are newer. Without any overlap the message times
 * tell which side of the window the page lies on.
 */
fun splitOlderMessages(existing: List<Message>, window: List<Message>): OlderSplit {
    val windowMessages = window.filter { it.text.isNotBlank() }
    val existingMessages = existing.filter { it.text.isNotBlank() }
    if (windowMessages.isEmpty()) return OlderSplit(emptyList(), emptyList())
    val overlap = longestOverlap(windowMessages, existingMessages)
    if (overlap != null) {
        return OlderSplit(
            older = windowMessages.take(overlap.windowStart),
            newer = windowMessages.drop(overlap.windowStart + overlap.length),
        )
    }
    if (existingMessages.isEmpty()) return OlderSplit(windowMessages, emptyList())
    val windowNewest = windowMessages.last().time
    val windowOldest = windowMessages.first().time
    return when {
        windowNewest <= existingMessages.first().time -> OlderSplit(windowMessages, emptyList())
        windowOldest >= existingMessages.last().time -> OlderSplit(emptyList(), windowMessages)
        else -> OlderSplit(windowMessages, emptyList())
    }
}

/**
 * Prepends an older page (oldest first) to the already loaded messages.
 * Both sides are oldest first; only the page tail overlapping the loaded head
 * is matched, and existing entries stay authoritative inside that overlap.
 */
fun mergeOlderMessages(existing: List<Message>, older: List<Message>): List<Message> {
    val page = older.filter { it.text.isNotBlank() }
    if (page.isEmpty()) return existing
    if (existing.isEmpty()) return page
    val maxOverlap = minOf(page.size, existing.size)
    for (overlap in maxOverlap downTo 1) {
        val pageStart = page.size - overlap
        if ((0 until overlap).all { sameTurn(page[pageStart + it], existing[it]) }) {
            return page.take(pageStart) + existing
        }
    }
    return page + existing
}

private data class Overlap(
    val windowStart: Int,
    val length: Int,
)

private fun longestOverlap(window: List<Message>, existing: List<Message>): Overlap? {
    if (window.isEmpty() || existing.isEmpty()) return null
    var best: Overlap? = null
    for (offset in -(window.size - 1)..(existing.size - 1)) {
        val windowStart = maxOf(0, -offset)
        val end = minOf(window.size, existing.size - offset)
        var runStart = windowStart
        for (i in windowStart until end) {
            if (sameTurn(window[i], existing[i + offset])) {
                val length = i - runStart + 1
                if (length > (best?.length ?: 0)) {
                    best = Overlap(runStart, length)
                }
            } else {
                runStart = i + 1
            }
        }
    }
    return best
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
    val remaining = incoming.toMutableList()
    return cached.filter { message ->
        val key = messageKey(message)
        var index = remaining.indexOfFirst { messageKey(it) == key }
        if (index < 0 && message.provisional && message.role == "user") {
            index = remaining.indexOfFirst {
                it.role == "user" && it.text == message.text && it.time >= message.time
            }
        }
        if (index >= 0) {
            remaining.removeAt(index)
            false
        } else {
            true
        }
    }
}

/** Same turn; an assistant turn may also continue and replace its cached partial answer. */
private fun messagesMatch(cached: Message, incoming: Message, continuation: Boolean): Boolean =
    messageKey(cached) == messageKey(incoming) ||
        provisionalMatch(cached, incoming) ||
        (continuation &&
            cached.role == "assistant" &&
            incoming.role == "assistant" &&
            cached.text.isNotBlank() &&
            cached.time <= incoming.time &&
            incoming.text.startsWith(cached.text))
