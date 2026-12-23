package de.hohlbein.agenteverywhere.shared

/**
 * The newest agent answer already handled, per session, as the background watch remembers
 * it. A session seen without an answer yet holds [UNANSWERED_SESSION] instead.
 */
data class AnswerSeen(val answers: Map<String, String> = emptyMap())

/** Where [AnswerWatcher] keeps its state between polls. */
interface AnswerSeenStore {
    fun load(): AnswerSeen

    fun save(seen: AnswerSeen)
}

/**
 * Identity of one finished agent answer. The bridge may reuse a timestamp for several
 * turns, so the text and its length are part of it too.
 */
fun answerFingerprint(message: Message): String =
    "${message.time}:${message.text.length}:${message.text.hashCode()}"

private fun fingerprintTime(fingerprint: String): Long =
    fingerprint.substringBefore(':').toLongOrNull() ?: 0L

/**
 * Marker for a session the watch has seen without a finished assistant answer. The next
 * answer counts as new, while a first sighting that already carries an answer stays
 * silent: after a fresh install the old answers are not news.
 */
const val UNANSWERED_SESSION = "unanswered"

// The file would otherwise grow with every session ever seen. Dropping the oldest
// fingerprints only costs a missed alert for a session silent for that long.
private const val MAX_SEEN_ANSWERS = 200

/**
 * Finds the agent answers that finished since the last poll.
 *
 * A session seen for the first time is remembered without a notification: after a
 * fresh install the old answers are not news. A session seen without an answer yet is
 * remembered as [UNANSWERED_SESSION], so its first answer is still reported. Only a
 * changed newest assistant message counts, so repeated polls and reused timestamps
 * stay quiet. A session whose turn is still running is skipped entirely: its newest
 * assistant message is only a partial answer, and recording it would hide the
 * finished one.
 */
class AnswerWatcher(private val store: AnswerSeenStore) {
    /** Sessions with a new answer; their messages already carry the newest state. */
    fun poll(sessions: List<Session>, isPending: (String) -> Boolean = { false }): List<Session> =
        pollAndDeliver(sessions, isPending) { true }

    /**
     * Like [poll], but [deliver] posts the card for a new answer and returns whether it
     * arrived. A failed or throwing delivery keeps the old fingerprint, so the next poll
     * reports the answer again instead of losing it. A pending check runs only for a
     * session that is new or whose answer changed, so unchanged sessions cost no request.
     */
    fun pollAndDeliver(
        sessions: List<Session>,
        isPending: (String) -> Boolean = { false },
        deliver: (Session) -> Boolean,
    ): List<Session> {
        val seen = runCatching { store.load() }.getOrDefault(AnswerSeen())
        val next = seen.answers.toMutableMap()
        val fresh = mutableListOf<Session>()
        for (session in sessions) {
            val previous = seen.answers[session.id]
            val answer = session.messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
            if (answer == null) {
                if (previous == null) next[session.id] = UNANSWERED_SESSION
                continue
            }
            val fingerprint = answerFingerprint(answer)
            if (previous == fingerprint) continue
            // A pending check that fails (the bridge answers 502 while a failed turn is
            // stored) must not kill the whole watch: skip the unknown turn, keep the rest.
            if (runCatching { isPending(session.id) }.getOrDefault(true)) continue
            if (previous == null) {
                // First sighting with an answer already there: old news, remember only.
                next[session.id] = fingerprint
                continue
            }
            if (!runCatching { deliver(session) }.getOrDefault(false)) continue
            next[session.id] = fingerprint
            fresh += session
        }
        if (next.size > MAX_SEEN_ANSWERS) {
            val kept = next.entries
                .sortedByDescending { fingerprintTime(it.value) }
                .take(MAX_SEEN_ANSWERS)
                .associate { it.key to it.value }
            next.clear()
            next.putAll(kept)
        }
        runCatching { store.save(AnswerSeen(next)) }
        return fresh
    }

    /**
     * Marks one answer as handled, for example after mark-as-read. A newer answer a
     * poll already recorded is kept, so an old card cannot replay it.
     */
    // shortcut: a poll and a mark can overwrite each other's file write; upgrade to a
    // locked store if a handled answer ever shows up again.
    fun markHandled(sessionId: String, fingerprint: String) {
        val seen = runCatching { store.load() }.getOrDefault(AnswerSeen())
        val stored = seen.answers[sessionId]
        if (stored != null && fingerprintTime(stored) > fingerprintTime(fingerprint)) return
        runCatching { store.save(seen.copy(answers = seen.answers + (sessionId to fingerprint))) }
    }
}
