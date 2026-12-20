package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.withContext

const val CHAT_TURNS = 5

/** Messages loaded and kept per chat; the cache keeps all of them, not only the visible tail. */
const val CHAT_HISTORY_LIMIT = 100

private const val FALLBACK_ERROR = "Could not reach the bridge"

class ChatState(
    private val client: BridgeClient,
    private val sessionId: String,
    private val cache: ChatCacheStore? = null,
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
    private var historyHash: String? = null

    val loading: Boolean get() = messages == null || waiting || reloading

    init {
        val cached = runCatching { cache?.load(sessionId) }.getOrNull()
        if (cached != null) {
            messages = cached.messages
            historyHash = cached.hash
            loaded = true
        }
    }

    fun beginLoad() {
        reloading = true
        unreachable = false
    }

    suspend fun load() {
        beginLoad()
        val result = withContext(ioDispatcher) {
            runCatching { fetchUpdate() }
        }
        result.onSuccess { update ->
            if (update.changed) {
                messages = mergeChatMessages(messages.orEmpty(), update.messages)
                update.hash?.let { historyHash = it }
            } else {
                if (messages == null) messages = emptyList()
                update.hash?.let { historyHash = it }
            }
            error = null
            unreachable = false
            loaded = true
        }.onFailure {
            if (messages == null) messages = emptyList()
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        reloading = false
        if (result.isSuccess) {
            withContext(ioDispatcher) { saveCache() }
        }
    }

    private fun fetchUpdate(): HistoryUpdate {
        val remoteHash = runCatching { client.historyHash(sessionId) }.getOrNull()
        val cachedHash = historyHash
        if (remoteHash != null && cachedHash != null) {
            if (remoteHash == cachedHash) {
                return HistoryUpdate(changed = false, hash = remoteHash)
            }
            val update = runCatching {
                client.historyUpdate(sessionId, cachedHash, CHAT_HISTORY_LIMIT)
            }.getOrNull()
            if (update != null) return update.copy(hash = update.hash ?: remoteHash)
        }
        val full = client.history(sessionId, limit = CHAT_HISTORY_LIMIT)
        return HistoryUpdate(
            changed = true,
            hash = remoteHash,
            messages = full,
            reset = cachedHash == null,
        )
    }

    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean {
        if (waiting || messages == null || text.isBlank()) return false
        waiting = true
        error = null
        onChanged()
        val result = withContext(ioDispatcher) {
            runCatching { sendReply(client, sessionId, text) }
        }
        if (result.isSuccess) {
            val reply = result.getOrThrow()
            messages = mergeChatMessages(
                messages.orEmpty(),
                listOf(reply.user, Message("assistant", reply.answer, reply.time)),
            )
            unreachable = false
        } else {
            val failure = result.exceptionOrNull()!!
            error = failure.message ?: FALLBACK_ERROR
            unreachable = failure.isBridgeUnreachable()
        }
        waiting = false
        onChanged()
        if (result.isSuccess) {
            withContext(ioDispatcher) { saveCache() }
        }
        return true
    }

    private fun saveCache() {
        val store = cache ?: return
        val current = messages ?: return
        runCatching { store.save(sessionId, ChatCache(historyHash, current)) }
    }
}
