package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.Message
import java.security.MessageDigest

/** Identity of one answer, the same for the say reply and for the history message. */
fun answerNotificationKey(sessionId: String, answer: Message): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(
        "$sessionId\n${answer.role}\n${answer.time}\n${answer.text}".toByteArray(Charsets.UTF_8),
    )
    return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** The one string the answer ledger persists, so tests can swap in a plain map. */
interface AnswerLedgerStore {
    fun read(): String?

    fun write(keys: String)
}

const val ANSWER_LEDGER_MAX = 64

/**
 * Remembers the last [max] answer keys this device already notified, so the same
 * answer never produces two notifications from the car, the phone chat or the
 * phone watch service.
 */
class AnswerLedger(
    private val store: AnswerLedgerStore,
    private val max: Int = ANSWER_LEDGER_MAX,
) {
    /** Returns false when this exact answer was already posted on this device. */
    fun remember(key: String): Boolean {
        val keys = (store.read() ?: "")
            .split('\n')
            .filter { it.isNotEmpty() }
            .toMutableList()
        if (key in keys) return false
        keys.add(key)
        while (keys.size > max) keys.removeAt(0)
        store.write(keys.joinToString("\n"))
        return true
    }
}
