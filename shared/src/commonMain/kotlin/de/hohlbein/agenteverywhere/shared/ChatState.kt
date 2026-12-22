package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

const val CHAT_TURNS = 10

/** Messages loaded and kept per chat; the cache keeps all of them, not only the visible tail. */
const val CHAT_HISTORY_LIMIT = 100

private const val FALLBACK_ERROR = "Could not reach the bridge"

private sealed interface SendUpdate {
    data class Partial(val text: String) : SendUpdate
    data class Activity(val activity: ToolActivity?) : SendUpdate
}

class ChatState(
    private val client: BridgeClient,
    private val sessionId: String,
    private val cache: ChatCacheStore? = null,
    private val historyLimit: Int = CHAT_HISTORY_LIMIT,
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
    var partialAnswer: String = ""
        private set
    var activity: ToolActivity? = null
        private set
    private var pendingElsewhere = false

    val activityState: ActivityState get() = activityStateFor(waiting || pendingElsewhere, activity)

    val loading: Boolean get() = messages == null || waiting || reloading

    init {
        val cached = runCatching { cache?.load(sessionId) }.getOrNull()
        if (cached != null) {
            messages = cached.messages.filter { it.text.isNotBlank() }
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
            val incoming = update.messages.filter { it.text.isNotBlank() }
            messages = when {
                update.reset && incoming.isEmpty() -> emptyList()
                update.changed -> mergeChatMessages(messages.orEmpty(), incoming)
                else -> messages ?: emptyList()
            }
            update.hash?.let { historyHash = it }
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
            if (!waiting) {
                val pending = withContext(ioDispatcher) {
                    runCatching { client.pendingTurn(sessionId) }.getOrNull()
                }
                pendingElsewhere = pending != null
                activity = if (pending != null) {
                    pending.activity ?: messages.orEmpty().lastOrNull()
                        ?.takeIf { it.role == "assistant" }
                        ?.activity
                } else {
                    null
                }
            }
            withContext(ioDispatcher) { saveCache() }
        } else if (!waiting) {
            pendingElsewhere = false
            activity = null
        }
    }

    private fun fetchUpdate(): HistoryUpdate {
        val cachedHash = historyHash
        if (cachedHash == null) {
            // One reset request returns the window and its hash; no separate hash call.
            val update = runCatching {
                client.historyUpdate(sessionId, null, historyLimit)
            }.getOrNull()
            if (update != null) {
                return update.copy(changed = true, reset = true)
            }
        } else {
            val remoteHash = runCatching { client.historyHash(sessionId) }.getOrNull()
            if (remoteHash != null) {
                if (remoteHash == cachedHash) {
                    return HistoryUpdate(changed = false, hash = remoteHash)
                }
                val update = runCatching {
                    client.historyUpdate(sessionId, cachedHash, historyLimit)
                }.getOrNull()
                if (update != null) return update.copy(hash = update.hash ?: remoteHash)
            }
        }
        val full = client.history(sessionId, limit = historyLimit)
        return HistoryUpdate(
            changed = true,
            messages = full,
            reset = cachedHash == null,
        )
    }

    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean {
        if (waiting || messages == null || text.isBlank()) return false
        waiting = true
        pendingElsewhere = false
        partialAnswer = ""
        activity = null
        error = null
        onChanged()
        val result = coroutineScope {
            val updates = Channel<SendUpdate>(Channel.UNLIMITED)
            val reply = async(ioDispatcher) {
                runCatching {
                    sendReply(
                        client,
                        sessionId,
                        text,
                        onPartial = { partial -> updates.trySend(SendUpdate.Partial(partial)) },
                        onActivity = { activity -> updates.trySend(SendUpdate.Activity(activity)) },
                    )
                }.also { updates.close() }
            }
            for (update in updates) {
                when (update) {
                    is SendUpdate.Partial -> if (update.text != partialAnswer) {
                        partialAnswer = update.text
                        onChanged()
                    }
                    is SendUpdate.Activity -> if (update.activity != activity) {
                        activity = update.activity
                        onChanged()
                    }
                }
            }
            reply.await()
        }
        if (result.isSuccess) {
            val reply = result.getOrThrow()
            partialAnswer = ""
            activity = null
            // A sent turn is always newer than the cached list; append it even when
            // the bridge reuses timestamps for several turns.
            messages = (messages.orEmpty() + listOf(
                reply.user,
                Message("assistant", reply.answer, reply.time),
            )).filter { it.text.isNotBlank() }
            unreachable = false
        } else {
            val failure = result.exceptionOrNull()!!
            partialAnswer = ""
            activity = null
            error = failure.message ?: FALLBACK_ERROR
            unreachable = failure.isBridgeUnreachable()
        }
        waiting = false
        onChanged()
        if (result.isSuccess && cache != null) {
            // Keep the old hash: the next open fetches the new tail and merges it,
            // including other channels' messages sent around this turn. No hash
            // round trip on the answer/notification path.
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
