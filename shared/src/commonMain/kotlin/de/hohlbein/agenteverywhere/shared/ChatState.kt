package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

const val CHAT_TURNS = 10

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
    var unreachable: Boolean = false
        private set
    var loaded: Boolean = false
        private set
    var reloading: Boolean = false
        private set
    var partialAnswer: String = ""
        private set

    val loading: Boolean get() = messages == null || waiting || reloading

    fun beginLoad() {
        reloading = true
        unreachable = false
    }

    suspend fun load() {
        beginLoad()
        val result = withContext(ioDispatcher) {
            runCatching { client.history(sessionId, limit = CHAT_TURNS) }
        }
        result.onSuccess {
            messages = it.filter { message -> message.text.isNotBlank() }.takeLast(CHAT_TURNS)
            error = null
            unreachable = false
            loaded = true
        }.onFailure {
            messages = emptyList()
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        reloading = false
    }

    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean {
        if (waiting || messages == null || text.isBlank()) return false
        waiting = true
        partialAnswer = ""
        error = null
        onChanged()
        val result = coroutineScope {
            val updates = Channel<String>(Channel.UNLIMITED)
            val reply = async(ioDispatcher) {
                runCatching {
                    sendReply(client, sessionId, text) { partial ->
                        updates.trySend(partial)
                    }
                }.also { updates.close() }
            }
            for (partial in updates) {
                if (partial != partialAnswer) {
                    partialAnswer = partial
                    onChanged()
                }
            }
            reply.await()
        }
        result.onSuccess { reply ->
            partialAnswer = ""
            messages = (messages.orEmpty() + listOf(
                reply.user,
                Message("assistant", reply.answer, reply.time),
            )).filter { message -> message.text.isNotBlank() }.takeLast(CHAT_TURNS)
            unreachable = false
        }.onFailure {
            partialAnswer = ""
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        waiting = false
        onChanged()
        return true
    }
}
