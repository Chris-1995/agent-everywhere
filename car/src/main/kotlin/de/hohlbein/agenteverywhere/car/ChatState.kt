package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.sendReply
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FALLBACK_ERROR = "Could not reach the bridge"

class ChatState(
    private val client: BridgeClient,
    private val sessionId: String,
) {
    var messages: List<Message>? = null
        private set
    var waiting: Boolean = false
        private set
    var error: String? = null
        private set

    val loading: Boolean get() = messages == null || waiting

    suspend fun load() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { client.history(sessionId, limit = CHAT_TURNS) }
        }
        loaded.onSuccess {
            messages = it.takeLast(CHAT_TURNS)
            error = null
        }.onFailure {
            messages = emptyList()
            error = it.message ?: FALLBACK_ERROR
        }
    }

    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean {
        if (waiting) return false
        waiting = true
        error = null
        onChanged()
        val result = withContext(Dispatchers.IO) {
            runCatching { sendReply(client, sessionId, text) }
        }
        result.onSuccess { reply ->
            messages = (messages.orEmpty() + listOf(
                reply.user,
                Message("assistant", reply.answer, reply.time),
            )).takeLast(CHAT_TURNS)
        }.onFailure {
            error = it.message ?: FALLBACK_ERROR
        }
        waiting = false
        onChanged()
        return true
    }
}
