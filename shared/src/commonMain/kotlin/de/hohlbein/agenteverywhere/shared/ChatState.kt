package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

const val CHAT_TURNS = 10

/** Visible messages requested per older page. */
const val CHAT_OLDER_PAGE = 20

/** Messages loaded and kept per chat; the cache keeps all of them, not only the visible tail. */
const val CHAT_HISTORY_LIMIT = 100

private const val FALLBACK_ERROR = "Could not reach the bridge"

enum class AudioSendResult { SENT, FAILED, REFUSED }

private sealed interface SendUpdate {
    data class Partial(val text: String) : SendUpdate
    data class Activity(val activity: ToolActivity?) : SendUpdate
    data class Accepted(val user: Message) : SendUpdate
}

/** A fetched older page separated from newer tail messages the bridge returned too. */
private data class OlderPage(
    val older: List<Message>,
    val newer: List<Message>,
    val next: String?,
    val hasMore: Boolean,
)

class ChatState(
    private val client: ChatApi,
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
    var loadingOlder: Boolean = false
        private set
    var hasMoreOlder: Boolean = false
        private set
    private var olderNext: String? = null
    private var olderExhausted: Boolean = false
    private var historyHash: String? = null
    private var localSendSeq = 0L
    var partialAnswer: String = ""
        private set
    var activity: ToolActivity? = null
        private set
    var pendingElsewhere: Boolean = false
        private set
    private val listeners = mutableListOf<() -> Unit>()

    val activityState: ActivityState get() = activityStateFor(waiting || pendingElsewhere, activity)

    fun addOnChangeListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeOnChangeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyChanged() {
        listeners.toList().forEach { it() }
    }

    val loading: Boolean get() = messages == null || waiting || reloading

    init {
        val cached = runCatching { cache?.load(sessionId) }.getOrNull()
        if (cached != null) {
            messages = cached.messages.filter { it.text.isNotBlank() }
            historyHash = cached.hash
            olderNext = cached.olderNext
            olderExhausted = cached.olderExhausted
            loaded = true
            hasMoreOlder = !olderExhausted
        }
    }

    fun beginLoad() {
        reloading = true
        unreachable = false
        notifyChanged()
    }

    suspend fun load() {
        beginLoad()
        val result = withContext(ioDispatcher) {
            runCatching { fetchUpdate() }
        }
        result.onSuccess { update ->
            val current = messages.orEmpty()
            val confirmed = current.filterNot(::isOptimistic)
            val synced = HistorySync.apply(update, currentCache().copy(messages = confirmed))
            val incoming = update.messages.filter { it.text.isNotBlank() }
            // History is authoritative for matched messages; unaccepted failed sends go away.
            messages = synced.messages + remainingOptimistic(current, incoming, confirmed)
            historyHash = synced.cache.hash
            olderNext = synced.cache.olderNext
            olderExhausted = synced.cache.olderExhausted
            hasMoreOlder = !olderExhausted
            error = null
            unreachable = false
            loaded = true
        }.onFailure {
            if (messages == null) messages = emptyList()
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        reloading = false
        notifyChanged()
        if (result.isSuccess) {
            if (!waiting) applyPending(pendingTurnOrNull())
            withContext(ioDispatcher) { saveCache() }
        } else if (!waiting) {
            applyPending(null)
        }
    }

    private fun currentCache(): ChatCache =
        ChatCache(historyHash, messages.orEmpty(), olderNext, olderExhausted)

    /** Loads the next older page, prepends it without duplicates, and saves the cache. */
    suspend fun loadOlder(): Boolean {
        if (loadingOlder || !hasMoreOlder || messages == null) return false
        loadingOlder = true
        notifyChanged()
        val current = messages.orEmpty().filterNot(::isOptimistic)
        val result = try {
            withContext(ioDispatcher) {
                try {
                    Result.success(fetchOlder(current))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Result.failure(failure)
                }
            }
        } finally {
            loadingOlder = false
        }
        var loadedPage = false
        result.onSuccess { page ->
            if (page != null) {
                loadedPage = true
                // Merge into the latest list: a send or refresh may have finished while
                // the older page was in flight. Newer tail messages belong at the end.
                val latest = messages.orEmpty()
                val latestConfirmed = latest.filterNot(::isOptimistic)
                val withOlder = mergeOlderMessages(latestConfirmed, page.older)
                val mergedConfirmed = mergeChatMessages(withOlder, page.newer)
                val incoming = (page.older + page.newer).filter { it.text.isNotBlank() }
                messages = mergedConfirmed + remainingOptimistic(latest, incoming, latestConfirmed)
                val more = page.hasMore && page.next != null
                olderNext = if (more) page.next else null
                hasMoreOlder = more
                if (!more) olderExhausted = true
            }
            // A null page is an unsupported legacy bridge; keep older pages available.
            error = null
            unreachable = false
        }.onFailure {
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        notifyChanged()
        if (result.isSuccess && loadedPage) {
            withContext(ioDispatcher) { saveCache() }
        }
        return result.isSuccess && loadedPage
    }

    /**
     * Walks from the known cursor (or from the newest page when the cursor is unknown)
     * until at least one message older than [current] appears. Raw pages can overlap
     * across calls and the newest page can carry messages newer than [current]; those
     * are returned separately so they are appended instead of prepended.
     */
    private fun fetchOlder(current: List<Message>): OlderPage? {
        var cursor = olderNext
        val accumulated = mutableListOf<Message>()
        val seenCursors = mutableSetOf<String>()
        while (true) {
            val page = client.historyPage(sessionId, cursor, CHAT_OLDER_PAGE) ?: return null
            accumulated.addAll(0, HistorySync.newPageMessages(page.messages, accumulated))
            val hasMore = page.hasMore && page.next != null
            val split = splitOlderMessages(current, accumulated)
            if (split.older.isNotEmpty() || !hasMore) {
                return OlderPage(split.older, split.newer, page.next, hasMore)
            }
            val next = page.next ?: return OlderPage(split.older, split.newer, null, false)
            if (next == cursor || !seenCursors.add(next)) {
                return OlderPage(split.older, split.newer, next, false)
            }
            cursor = next
        }
    }

    private suspend fun pendingTurnOrNull(): PendingTurn? = withContext(ioDispatcher) {
        runCatching { client.pendingTurn(sessionId) }.getOrNull()
    }

    private fun applyPending(pending: PendingTurn?) {
        pendingElsewhere = pending != null
        activity = pending?.activity
    }

    /** Re-checks a turn started elsewhere; reloads history once it ends. */
    suspend fun refreshPending() {
        if (waiting) return
        val result = withContext(ioDispatcher) {
            runCatching { client.pendingTurn(sessionId) }
        }
        if (result.isFailure) {
            // A reachable HTTP error (e.g. the bridge's 502 for a failed turn) ends the
            // remote turn; only transport failures are retried.
            if (result.exceptionOrNull() !is BridgeResponseException || !pendingElsewhere) return
            applyPending(null)
            load()
            return
        }
        val pending = result.getOrNull()
        if (pending != null) {
            applyPending(pending)
            notifyChanged()
        } else if (pendingElsewhere) {
            applyPending(null)
            load()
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

    /**
     * Returns true when the bridge accepted the message (or the full turn completed).
     * Returns false when the send was refused locally or never accepted; [error] holds the
     * failure and an unaccepted optimistic bubble is marked failed.
     */
    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean {
        if (waiting || messages == null || text.isBlank()) return false
        val trimmed = text.trim()
        return sendOptimistic(trimmed, onChanged) { onPartial, onActivity, onAccepted ->
            sendReply(
                client,
                sessionId,
                text,
                onPartial = onPartial,
                onActivity = onActivity,
                onAccepted = onAccepted,
            )
        }
    }

    /** Sends a recorded voice message (16 kHz mono 16-bit PCM) through the bridge. */
    suspend fun sendAudio(pcm16Mono16k: ByteArray, onChanged: () -> Unit = {}): AudioSendResult {
        if (waiting || messages == null || pcm16Mono16k.isEmpty()) return AudioSendResult.REFUSED
        val accepted = sendOptimistic("Voice message", onChanged) { onPartial, onActivity, onAccepted ->
            client.sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity, onAccepted)
        }
        return if (accepted) AudioSendResult.SENT else AudioSendResult.FAILED
    }

    private suspend fun sendOptimistic(
        localText: String,
        onChanged: () -> Unit,
        request: ((String) -> Unit, (ToolActivity?) -> Unit, (Message) -> Unit) -> Reply,
    ): Boolean {
        fun changed() {
            onChanged()
            notifyChanged()
        }
        val localId = "local-${++localSendSeq}"
        val optimistic = Message(
            role = "user",
            text = localText,
            state = MessageState.Sending,
            localId = localId,
        )
        val baseline = messages.orEmpty().filterNot {
            it.state == MessageState.Failed || it.state == MessageState.Sending
        }
        // Drop stale failed/sending bubbles from previous sends. Keep accepted Queued
        // orphans: the bridge has them and history reconciliation will replace them once
        // their id appears in the loaded history.
        messages = baseline + optimistic
        var acceptedByBridge = false
        waiting = true
        partialAnswer = ""
        activity = null
        error = null
        changed()
        val result = coroutineScope {
            val updates = Channel<SendUpdate>(Channel.UNLIMITED)
            val reply = async(ioDispatcher) {
                runCatching {
                    request(
                        { partial -> updates.trySend(SendUpdate.Partial(partial)) },
                        { activity -> updates.trySend(SendUpdate.Activity(activity)) },
                        { user -> updates.trySend(SendUpdate.Accepted(user)) },
                    )
                }.also { updates.close() }
            }
            for (update in updates) {
                when (update) {
                    is SendUpdate.Partial -> if (update.text != partialAnswer) {
                        partialAnswer = update.text
                        changed()
                    }
                    is SendUpdate.Activity -> if (update.activity != activity) {
                        activity = update.activity
                        changed()
                    }
                    is SendUpdate.Accepted -> {
                        acceptedByBridge = true
                        val accepted = update.user
                        val current = messages.orEmpty()
                        val updated = current.map { message ->
                            if (message.localId == localId) {
                                message.copy(
                                    text = accepted.text.ifBlank { message.text },
                                    id = accepted.id,
                                    time = accepted.time,
                                    page = accepted.page ?: message.page,
                                    state = MessageState.Queued,
                                )
                            } else {
                                message
                            }
                        }
                        if (updated != current) {
                            messages = updated
                            changed()
                        }
                    }
                }
            }
            reply.await()
        }
        if (result.isSuccess) {
            val reply = result.getOrThrow()
            partialAnswer = ""
            applyPending(null)
            // Replace this send's bubble with the stored turn. A copy already loaded by a
            // concurrent history refresh stays in place so confirmed history is not reordered.
            // Keep other Queued orphans so history reconciliation can replace them.
            val confirmed = messages.orEmpty().filterNot {
                it.localId == localId || it.state == MessageState.Failed || it.state == MessageState.Sending
            }
            messages = appendSent(
                confirmed,
                listOf(
                    reply.user.copy(state = MessageState.Delivered),
                    Message(
                        role = "assistant",
                        text = reply.answer,
                        time = reply.time,
                        page = reply.page,
                        state = MessageState.Delivered,
                    ),
                ),
                baseline,
            )
            unreachable = false
        } else {
            val failure = result.exceptionOrNull()!!
            partialAnswer = ""
            // A 409 means a turn still runs elsewhere; keep its activity visible.
            applyPending(if (failure is BridgeResponseException) pendingTurnOrNull() else null)
            if (acceptedByBridge) {
                // The bridge accepted the message; polling the answer failed after that.
                // Keep the bubble queued and the error, but do not restore the composer.
                error = failure.message ?: FALLBACK_ERROR
                unreachable = failure.isBridgeUnreachable()
            } else {
                messages = messages.orEmpty().map { message ->
                    if (message.localId == localId) {
                        message.copy(state = MessageState.Failed)
                    } else {
                        message
                    }
                }
                error = failure.message ?: FALLBACK_ERROR
                unreachable = failure.isBridgeUnreachable()
            }
            waiting = false
            changed()
            return acceptedByBridge
        }
        waiting = false
        changed()
        if (cache != null) {
            // Keep the old hash: the next open fetches the new tail and merges it,
            // including other channels' messages sent around this turn. No hash
            // round trip on the answer/notification path.
            withContext(ioDispatcher) { saveCache() }
        }
        return true
    }


    private fun isOptimistic(message: Message): Boolean =
        message.state != null && message.state != MessageState.Delivered

    private fun remainingOptimistic(
        current: List<Message>,
        incoming: List<Message>,
        confirmed: List<Message>,
    ): List<Message> {
        val optimistic = current.filter(::isOptimistic)
        if (optimistic.isEmpty()) return emptyList()
        val confirmedLastTime = confirmed.maxOfOrNull { it.time } ?: 0L
        return optimistic.filter { message ->
            val matchedByIdentity = incoming.any { sameMessage(message, it) }
            // A sending bubble has no accepted id/time yet. While one send is in flight
            // (send/sendAudio refuse concurrent sends) the first newer user message in
            // history is that send, even when the stored text differs (e.g. voice).
            // The bridge may reuse timestamps, so accept >= last confirmed time, but
            // only for a message that is not already in the confirmed list.
            val matchedSending = message.state == MessageState.Sending &&
                incoming.any { candidate ->
                    candidate.role == message.role &&
                        candidate.time >= confirmedLastTime &&
                        !confirmed.any { sameMessage(it, candidate) }
                }
            if (matchedByIdentity || matchedSending) {
                false
            } else {
                // A failed send never reached the bridge and disappears on reload.
                message.state != MessageState.Failed
            }
        }
    }

    /**
     * Merges a confirmed turn, replacing the matching copy in place so history order
     * stays stable. A copy is matched by bridge id when the reply carries one, otherwise
     * only a copy that arrived after [baseline] (a concurrent history refresh) may be
     * replaced; an older identical turn with a reused timestamp is kept and the new
     * turn is appended.
     */
    private fun appendSent(
        known: List<Message>,
        sent: List<Message>,
        baseline: List<Message>,
    ): List<Message> {
        val result = known.toMutableList()
        for (message in sent) {
            if (message.text.isBlank()) continue
            val id = message.id?.trim()?.takeIf { it.isNotEmpty() }
            val index = if (id != null) {
                result.indexOfFirst { it.id?.trim() == id }
            } else {
                result.indexOfFirst { candidate ->
                    (sameMessage(candidate, message, exactText = true) ||
                        sameMessage(candidate, message, continuation = true)) &&
                        !baseline.any { sameMessage(it, candidate, exactText = true) }
                }
            }
            if (index >= 0) {
                val existing = result[index]
                result[index] = message.copy(id = message.id ?: existing.id)
            } else {
                result += message
            }
        }
        return result
    }

    private fun saveCache() {
        val store = cache ?: return
        val current = messages?.filterNot(::isOptimistic) ?: return
        runCatching {
            store.save(
                sessionId,
                ChatCache(historyHash, current, olderNext, olderExhausted),
            )
        }
    }
}
