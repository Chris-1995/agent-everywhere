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
            if ((0 until overlap).all { sameMessage(messages[start + it], accumulated[it]) }) {
                return messages.dropLast(overlap)
            }
        }
        return messages
    }
}

private fun messageId(message: Message): String? =
    message.id?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Identity used to match a cached message with its bridge counterpart: the bridge
 * message id when present, otherwise role and time.
 */
fun messageKey(message: Message): String =
    messageId(message) ?: "${message.role}|${message.time}"

/** Unmatched messages before the loaded window and after it. */
data class OlderSplit(
    val older: List<Message>,
    val newer: List<Message>,
)

/** A sent user message matches its delivered history message once its time changes. */
private fun provisionalMatch(cached: Message, incoming: Message): Boolean =
    cached.provisional && cached.role == "user" && incoming.role == "user" &&
        cached.text == incoming.text && cached.time <= incoming.time

/**
 * One identity rule for a pair of messages across cache merge, reload reconciliation
 * and send append. When both sides have a bridge id, only the id decides. A missing
 * id falls back to role and time, with user text required to agree because two user
 * turns can share a timestamp; assistant text may be replaced in place. A provisional
 * sent user message matches its stored history copy once the delivery time arrives.
 * With [continuation] a newer assistant answer that starts with the cached partial
 * text also matches.
 */
fun sameMessage(
    a: Message,
    b: Message,
    continuation: Boolean = false,
    exactText: Boolean = false,
): Boolean {
    val aId = messageId(a)
    val bId = messageId(b)
    if (aId != null && bId != null) return aId == bId
    if (!exactText && (provisionalMatch(a, b) || provisionalMatch(b, a))) return true
    if (a.role == b.role && a.time == b.time) {
        if (exactText) return a.text == b.text
        if (a.role == "assistant" || a.text == b.text) return true
    }
    return !exactText && continuation &&
        a.role == "assistant" && b.role == "assistant" &&
        a.text.isNotBlank() &&
        a.time <= b.time &&
        b.text.startsWith(a.text)
}

/**
 * Matches a message a send appended against an entry already in the list: by
 * bridge id, as a provisional copy once delivered, as an exact repeat, or as a
 * continued assistant answer. Two assistant messages that share a timestamp but
 * carry unrelated text are distinct turns and both stay visible.
 */
fun matchesSentMessage(candidate: Message, sent: Message): Boolean {
    val candidateId = messageId(candidate)
    val sentId = messageId(sent)
    if (candidateId != null && sentId != null) return candidateId == sentId
    if (provisionalMatch(candidate, sent) || provisionalMatch(sent, candidate)) return true
    if (sameMessage(candidate, sent, exactText = true)) return true
    return candidate.role == "assistant" && sent.role == "assistant" &&
        candidate.text.isNotBlank() &&
        candidate.time <= sent.time &&
        sent.text.startsWith(candidate.text)
}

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
        if ((0 until overlap).all { sameMessage(page[pageStart + it], existing[it]) }) {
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
            if (sameMessage(window[i], existing[i + offset])) {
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
                if (!sameMessage(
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
        val match = remaining.indexOfFirst { sameMessage(message, it) }
        if (match >= 0) {
            remaining.removeAt(match)
            false
        } else {
            true
        }
    }
}
