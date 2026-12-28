package de.hohlbein.agenteverywhere.shared

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

const val CHAT_TURNS = 10

/** Visible messages requested per older page. */
const val CHAT_OLDER_PAGE = 20

/** Messages loaded and kept per chat; the cache keeps all of them, not only the visible tail. */
const val CHAT_HISTORY_LIMIT = 100

private const val FALLBACK_ERROR = "Could not reach the bridge"

/** Retries of a send the bridge's turn lock rejected for a moment. */
private const val SEND_CONFLICT_RETRIES = 20
private const val SEND_CONFLICT_RETRY_MS = 500L

enum class AudioSendResult { SENT, FAILED, REFUSED }

/** Outcome of one send: [answer] is the assistant message this send appended, if any. */
data class SendOutcome(val handled: Boolean, val answer: Message? = null)

/** Outcome of one voice send; [answer] is the message this send appended, if any. */
data class AudioSendOutcome(
    val result: AudioSendResult,
    val answer: Message? = null,
)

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
    var messages: List<Message>? by mutableStateOf(null)
        private set
    var sending: Int by mutableStateOf(0)
        private set

    /** True while at least one own send runs; it never blocks another send. */
    val waiting: Boolean get() = sending > 0

    /** Prompts opencode still holds in the inbox, mirrored from the bridge. */
    var pending: List<PendingMessage> by mutableStateOf(emptyList())
        private set
    var error: String? by mutableStateOf(null)
        private set
    var unreachable: Boolean by mutableStateOf(false)
        private set
    var loaded: Boolean by mutableStateOf(false)
        private set
    var reloading: Boolean by mutableStateOf(false)
        private set
    var loadingOlder: Boolean by mutableStateOf(false)
        private set
    var hasMoreOlder: Boolean by mutableStateOf(false)
        private set
    private var olderNext: String? = null
    private var olderExhausted: Boolean = false
    private var historyHash: String? = null
    var partialAnswer: String by mutableStateOf("")
        private set
    var activity: ToolActivity? by mutableStateOf(null)
        private set
    // The send whose stream currently owns the shared preview/activity fields. A send
    // finishing must not wipe another concurrent turn's preview or tool activity.
    private var partialOwnerSeq: Long? = null
    private var activityOwnerSeq: Long? = null
    var pendingElsewhere: Boolean by mutableStateOf(false)
        private set
    // Follow-up sends whose inbox prompt was cancelled/edited while the HTTP request
    // was still in flight. Follow-ups are sends made while another send or a turn
    // started elsewhere runs; the turn-owner send must never be suppressed.
    private data class ActiveSend(
        val seq: Long,
        val text: String,
        val followUp: Boolean,
        val audio: Boolean = false,
    )
    private data class SendCompletion(
        val messages: List<Message>,
        val successful: Boolean,
        val answer: Message? = null,
        val baseline: List<Message> = emptyList(),
    )
    private data class AppendedSend(val appended: Boolean, val answer: Message?)
    private data class PreparedSend(
        val seq: Long,
        val localId: String,
        val baseline: List<Message>,
    )
    private var sendSeqCounter = 0L
    private val activeSends = mutableListOf<ActiveSend>()
    private val sendCompletions = mutableMapOf<Long, SendCompletion>()
    private val cancelledSendSeqs = mutableSetOf<Long>()
    // Inbox item ids cancelled while a send is in flight; the steered reply carries the
    // same opencode user message id and matches authoritatively.
    private val cancelledInboxIds = mutableSetOf<String>()
    private val listeners = mutableListOf<() -> Unit>()
    // Concurrent sends can resume on different dispatcher threads, so every state
    // transition below is serialized with this reentrant lock. Nothing suspends while
    // it is held; network calls and cache writes stay outside.
    private val stateLock = Any()

    private fun <T> locked(block: () -> T): T = withStateLock(stateLock, block)

    val activityState: ActivityState get() = activityStateFor(waiting || pendingElsewhere, activity)

    fun addOnChangeListener(listener: () -> Unit) {
        locked { listeners += listener }
    }

    fun removeOnChangeListener(listener: () -> Unit) {
        locked { listeners -= listener }
    }

    private fun notifyChanged() {
        val current = locked { listeners.toList() }
        current.forEach { it() }
    }

    val loading: Boolean get() = messages == null || waiting || reloading

    init {
        val cached = runCatching { cache?.load(sessionId) }.getOrNull()
        if (cached != null) {
            locked {
                messages = cached.messages.filter { it.text.isNotBlank() }
                historyHash = cached.hash
                olderNext = cached.olderNext
                olderExhausted = cached.olderExhausted
                loaded = true
                hasMoreOlder = !olderExhausted
            }
        }
    }

    fun beginLoad() {
        locked {
            reloading = true
            unreachable = false
        }
        notifyChanged()
    }

    suspend fun load() {
        beginLoad()
        val cachedHash = locked { historyHash }
        val result = withContext(ioDispatcher) {
            runCatching { fetchUpdate(cachedHash) }
        }
        result.onSuccess { update ->
            locked {
                val current = messages.orEmpty()
                val confirmed = current.filterNot(::isOptimistic)
                val synced = HistorySync.apply(update, currentCache().copy(messages = confirmed))
                val incoming = update.messages.filter { it.text.isNotBlank() }
                // History is authoritative for matched messages; unaccepted failed sends go away.
                messages = mergeOptimistic(current, synced.messages, incoming, confirmed)
                historyHash = synced.cache.hash
                olderNext = synced.cache.olderNext
                olderExhausted = synced.cache.olderExhausted
                hasMoreOlder = !olderExhausted
                error = null
                unreachable = false
                loaded = true
            }
        }.onFailure {
            locked {
                if (messages == null) messages = emptyList()
                error = it.message ?: FALLBACK_ERROR
                unreachable = it.isBridgeUnreachable()
            }
        }
        locked { reloading = false }
        // Apply a pending turn before notifying so listeners (and the poll loop)
        // see a turn that is already running elsewhere on the first load.
        if (result.isSuccess) {
            val shouldCheckPending = locked { !waiting }
            if (shouldCheckPending) {
                val pending = pendingTurnOrNull()
                locked { applyPending(pending) }
            }
            notifyChanged()
            saveCache()
        } else {
            locked { if (!waiting) applyPending(null) }
            notifyChanged()
        }
    }

    private fun currentCache(): ChatCache = locked {
        ChatCache(historyHash, messages.orEmpty(), olderNext, olderExhausted)
    }

    /** Loads the next older page, prepends it without duplicates, and saves the cache. */
    suspend fun loadOlder(): Boolean {
        val start = locked {
            if (loadingOlder || !hasMoreOlder || messages == null) {
                null
            } else {
                loadingOlder = true
                Pair(messages.orEmpty().filterNot(::isOptimistic), olderNext)
            }
        } ?: return false
        notifyChanged()
        val current = start.first
        val startCursor = start.second
        val result = try {
            withContext(ioDispatcher) {
                try {
                    Result.success(fetchOlder(current, startCursor))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Result.failure(failure)
                }
            }
        } finally {
            locked { loadingOlder = false }
        }
        var loadedPage = false
        result.onSuccess { page ->
            if (page != null) {
                loadedPage = true
                // Merge into the latest list: a send or refresh may have finished while
                // the older page was in flight. Newer tail messages belong at the end.
                locked {
                    val latest = messages.orEmpty()
                    val latestConfirmed = latest.filterNot(::isOptimistic)
                    val withOlder = mergeOlderMessages(latestConfirmed, page.older)
                    val mergedConfirmed = mergeChatMessages(withOlder, page.newer)
                    val incoming = (page.older + page.newer).filter { it.text.isNotBlank() }
                    messages = mergeOptimistic(latest, mergedConfirmed, incoming, latestConfirmed)
                    val more = page.hasMore && page.next != null
                    olderNext = if (more) page.next else null
                    hasMoreOlder = more
                    if (!more) olderExhausted = true
                }
            }
            // A null page is an unsupported legacy bridge; keep older pages available.
            locked {
                error = null
                unreachable = false
            }
        }.onFailure {
            locked {
                error = it.message ?: FALLBACK_ERROR
                unreachable = it.isBridgeUnreachable()
            }
        }
        notifyChanged()
        if (result.isSuccess && loadedPage) {
            saveCache()
        }
        return result.isSuccess && loadedPage
    }

    /**
     * Walks from the known cursor (or from the newest page when the cursor is unknown)
     * until at least one message older than [current] appears. Raw pages can overlap
     * across calls and the newest page can carry messages newer than [current]; those
     * are returned separately so they are appended instead of prepended.
     */
    private fun fetchOlder(current: List<Message>, startCursor: String?): OlderPage? {
        var cursor = startCursor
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
        locked {
            pendingElsewhere = pending != null
            if (pending != null) {
                activity = pending.activity
                activityOwnerSeq = null
            } else if (activityOwnerSeq == null || activeSends.none { it.seq == activityOwnerSeq }) {
                activity = null
                activityOwnerSeq = null
            }
        }
    }

    private fun clearPartialIfOwnedBy(seq: Long) {
        locked {
            if (partialOwnerSeq == seq) {
                partialAnswer = ""
                partialOwnerSeq = null
            }
        }
    }

    private fun clearActivityIfOwnedBy(seq: Long) {
        locked {
            if (activityOwnerSeq == seq) {
                activity = null
                activityOwnerSeq = null
            }
        }
    }

    /** Re-checks a turn started elsewhere; reloads history once it ends. */
    suspend fun refreshPending() {
        if (locked { waiting }) return
        val result = withContext(ioDispatcher) {
            runCatching { client.pendingTurn(sessionId) }
        }
        // A send started while pendingTurn was in flight must not have its history
        // reload race this refresh; the next poll picks the ended turn up.
        if (locked { waiting }) return
        if (result.isFailure) {
            // A reachable HTTP error (e.g. the bridge's 502 for a failed turn) ends the
            // remote turn; only transport failures are retried.
            val reachableFailure = locked {
                result.exceptionOrNull() is BridgeResponseException && pendingElsewhere
            }
            if (!reachableFailure) return
            locked { applyPending(null) }
            load()
            return
        }
        val pending = result.getOrNull()
        if (pending != null) {
            locked { applyPending(pending) }
            notifyChanged()
        } else if (locked { pendingElsewhere }) {
            locked { applyPending(null) }
            load()
        }
    }

    /** Reads the undelivered prompts from the bridge; a failure keeps the last list. */
    suspend fun refreshInbox() {
        val items = withContext(ioDispatcher) {
            runCatching { client.inbox(sessionId) }.getOrNull()
        } ?: return
        locked { pending = items }
        notifyChanged()
    }

    /** Drops one pending prompt from opencode's inbox; false keeps it in the list. */
    suspend fun cancelPending(itemId: String): Boolean {
        val snapshot = locked {
            Pair(pending.firstOrNull { it.id == itemId }, pending.size == 1)
        }
        val item = snapshot.first
        val onlyPending = snapshot.second
        val result = withContext(ioDispatcher) {
            runCatching { client.cancelInbox(sessionId, itemId) }
        }
        result.exceptionOrNull()?.let { failure ->
            locked { error = failure.message ?: FALLBACK_ERROR }
        }
        if (!result.getOrDefault(false)) return false
        locked {
            if (activeSends.isNotEmpty()) cancelledInboxIds += itemId
            if (item != null) {
                // Only follow-up sends (queued/steered while a turn was already running) live in
                // the bridge inbox. The original turn-owner send is not an inbox item; mapping it
                // to a cancelled inbox row would suppress that turn's real result.
                // The bridge trims typed prompts before storing them, so compare trimmed text.
                val itemText = item.text.trim()
                val sameTextSends = activeSends.filter {
                    it.followUp && !it.audio && it.text == itemText && it.seq !in cancelledSendSeqs
                }
                // Suppress only when the local follow-up is unambiguous. Same text can be sent
                // more than once and inbox/local order can diverge; a wrong position match would
                // hide the wrong answer. When ambiguous, leave the completed result visible.
                val cancelledSeq = when {
                    sameTextSends.size == 1 -> sameTextSends.single().seq
                    // An audio follow-up has no local transcript to compare; without a reply id
                    // (older bridge) match it only when it is the sole pending row.
                    sameTextSends.isEmpty() && onlyPending ->
                        activeSends.filter {
                            it.followUp && it.audio && it.seq !in cancelledSendSeqs
                        }.singleOrNull()?.seq
                    else -> null
                }
                if (cancelledSeq != null) {
                    cancelledSendSeqs += cancelledSeq
                    // The cancelled prompt must not stay visible as a sending bubble.
                    removeOptimistic(optimisticId(cancelledSeq))
                }
            }
            // A queued bubble whose prompt was cancelled from the inbox goes away too.
            val cancelledOrphanIds = messages.orEmpty()
                .filter { isOptimistic(it) && it.id == itemId }
                .mapNotNull { it.localId }
            cancelledOrphanIds.forEach(::removeOptimistic)
            pending = pending.filterNot { it.id == itemId }
        }
        notifyChanged()
        refreshInbox()
        return true
    }

    private fun consumeCancelledPending(seq: Long): Boolean =
        locked { cancelledSendSeqs.remove(seq) }

    private fun fetchUpdate(cachedHash: String?): HistoryUpdate {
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

    /** Returns true when the send completed; false when not attempted or not accepted. */
    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean =
        sendWithOutcome(text, onChanged).handled

    /**
     * Sends a prompt and reports the assistant message this send actually appended.
     * The answer is null while the completion waits behind an earlier send, and for
     * cancelled or failed sends, so callers never report a stale or duplicate answer.
     */
    suspend fun sendWithOutcome(text: String, onChanged: () -> Unit = {}): SendOutcome {
        if (locked { messages == null } || text.isBlank()) return SendOutcome(handled = false)
        return sendTurn(text, onChanged) { onPartial, onActivity, onAccepted ->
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
    suspend fun sendAudio(pcm16Mono16k: ByteArray, onChanged: () -> Unit = {}): AudioSendResult =
        sendAudioWithOutcome(pcm16Mono16k, onChanged).result

    /** Sends a voice message and reports the assistant message it actually appended. */
    suspend fun sendAudioWithOutcome(
        pcm16Mono16k: ByteArray,
        onChanged: () -> Unit = {},
    ): AudioSendOutcome {
        if (locked { messages == null } || pcm16Mono16k.isEmpty()) {
            return AudioSendOutcome(AudioSendResult.REFUSED)
        }
        val outcome = sendTurn("", onChanged, audio = true) { onPartial, onActivity, onAccepted ->
            client.sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity, onAccepted)
        }
        return AudioSendOutcome(
            if (outcome.handled) AudioSendResult.SENT else AudioSendResult.FAILED,
            outcome.answer,
        )
    }

    private fun optimisticId(seq: Long): String = "local-$seq"

    private suspend fun sendTurn(
        sentText: String,
        onChanged: () -> Unit,
        audio: Boolean = false,
        request: ((String) -> Unit, (ToolActivity?) -> Unit, (Message) -> Unit) -> Reply,
    ): SendOutcome {
        fun changed() {
            onChanged()
            notifyChanged()
        }
        val prepared = locked {
            val seq = ++sendSeqCounter
            val followUp = sending > 0 || pendingElsewhere
            val localId = optimisticId(seq)
            val baseline = messages.orEmpty().filterNot {
                it.state == MessageState.Failed || it.state == MessageState.Sending
            }
            activeSends += ActiveSend(seq, sentText.trim(), followUp, audio)
            sending++
            val optimisticText = if (audio) "Voice message" else sentText.trim()
            if (optimisticText.isNotEmpty()) {
                messages = messages.orEmpty()
                    .filterNot { it.state == MessageState.Failed }
                    .filterNot { it.localId == localId } +
                    Message(
                        role = "user",
                        text = optimisticText,
                        state = MessageState.Sending,
                        localId = localId,
                    )
            }
            if (sending == 1) {
                partialAnswer = ""
                partialOwnerSeq = null
                activity = null
                activityOwnerSeq = null
            }
            error = null
            PreparedSend(seq, localId, baseline)
        }
        val seq = prepared.seq
        val localId = prepared.localId
        val baseline = prepared.baseline
        changed()
        var acceptedByBridge = false
        var completed = false
        try {
            var result: Result<Reply>? = null
            var conflicts = 0
            while (true) {
                locked {
                    if (sending == 1) {
                        partialAnswer = ""
                        partialOwnerSeq = null
                        activity = null
                        activityOwnerSeq = null
                    }
                }
                val attempt = coroutineScope {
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
                        val visible = locked {
                            when (update) {
                                is SendUpdate.Partial -> {
                                    // A later send owns the shared preview; a late chunk from
                                    // an earlier poll must not overwrite or clear it.
                                    val ownedByLater = partialOwnerSeq?.let { it > seq } == true
                                    if (ownedByLater) {
                                        false
                                    } else {
                                        val observed = update.text != partialAnswer
                                        partialAnswer = update.text
                                        partialOwnerSeq = seq
                                        observed
                                    }
                                }
                                is SendUpdate.Activity -> {
                                    val ownedByLater = activityOwnerSeq?.let { it > seq } == true
                                    if (ownedByLater) {
                                        false
                                    } else {
                                        val observed = update.activity != activity
                                        activity = update.activity
                                        activityOwnerSeq = if (update.activity == null) null else seq
                                        observed
                                    }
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
                                        true
                                    } else {
                                        false
                                    }
                                }
                            }
                        }
                        if (visible) changed()
                    }
                    reply.await()
                }
                result = attempt
                val failure = attempt.exceptionOrNull()
                if (failure == null || !failure.isTurnConflict() || conflicts >= SEND_CONFLICT_RETRIES) break
                conflicts++
                delay(SEND_CONFLICT_RETRY_MS)
            }
            val finalResult = result!!
            val replyInboxId = finalResult.getOrNull()?.inboxId
            val cancelled = locked {
                if (finalResult.isSuccess && replyInboxId != null) {
                    // The bridge returns the steered prompt's inbox id, so decide by id and
                    // ignore any ambiguous text fallback that was recorded at cancel time.
                    cancelledSendSeqs.remove(seq)
                    cancelledInboxIds.remove(replyInboxId)
                } else {
                    consumeCancelledPending(seq)
                }
            }
            if (cancelled) {
                val appended = locked {
                    removeOptimistic(localId)
                    if (sending == 1) {
                        partialAnswer = ""
                        partialOwnerSeq = null
                    } else {
                        clearPartialIfOwnedBy(seq)
                    }
                    clearActivityIfOwnedBy(seq)
                    // A cancelled follow-up to a turn running elsewhere keeps that remote turn
                    // pending, so the screen keeps polling and reloads its finished history.
                    if (!pendingElsewhere) applyPending(null)
                    completeSend(seq, SendCompletion(emptyList(), false)).appended
                }
                completed = true
                if (appended && cache != null) {
                    saveCache()
                }
                if (locked { !unreachable }) refreshInbox()
                return SendOutcome(handled = true)
            }
            val completion = if (finalResult.isSuccess) {
                val reply = finalResult.getOrThrow()
                // Clear only this send's preview/activity; another send polling the next
                // turn keeps its current stream.
                locked {
                    clearPartialIfOwnedBy(seq)
                    clearActivityIfOwnedBy(seq)
                    applyPending(null)
                }
                val answer = Message(
                    role = "assistant",
                    text = reply.answer,
                    time = reply.time,
                    page = reply.page,
                    state = MessageState.Delivered,
                )
                SendCompletion(
                    listOf(
                        reply.user.copy(provisional = true, state = MessageState.Delivered),
                        answer,
                    ),
                    successful = true,
                    answer = answer,
                    baseline = baseline,
                )
            } else {
                val failure = finalResult.exceptionOrNull()!!
                locked {
                    if (sending == 1) {
                        partialAnswer = ""
                        partialOwnerSeq = null
                    } else {
                        clearPartialIfOwnedBy(seq)
                    }
                    clearActivityIfOwnedBy(seq)
                }
                val conflict = failure.isTurnConflict()
                // A 409 means the prompt was not accepted this moment; keep remote activity
                // visible and let the caller restore the text without an error row.
                val pendingNow = if (failure is BridgeResponseException) pendingTurnOrNull() else null
                locked {
                    applyPending(pendingNow)
                    if (!conflict) {
                        error = failure.message ?: FALLBACK_ERROR
                        unreachable = failure.isBridgeUnreachable()
                    }
                    if (!acceptedByBridge) {
                        // The bridge never accepted this send: keep the bubble as failed so the
                        // reload drops it and the screen restores the text in the composer.
                        messages = messages.orEmpty().map { message ->
                            if (message.localId == localId) {
                                message.copy(state = MessageState.Failed)
                            } else {
                                message
                            }
                        }
                    }
                }
                SendCompletion(emptyList(), false, baseline = baseline)
            }
            val appendedSend = locked { completeSend(seq, completion) }
            completed = true
            if (appendedSend.appended && cache != null) {
                // Keep the old hash: the next open fetches the new tail and merges it,
                // including other channels' messages sent around this turn. No hash
                // round trip on the answer/notification path.
                saveCache()
            }
            if (locked { !unreachable }) refreshInbox()
            return SendOutcome(
                handled = finalResult.isSuccess || acceptedByBridge,
                answer = appendedSend.answer,
            )
        } finally {
            if (!completed) {
                val appended = locked {
                    removeOptimistic(localId)
                    clearPartialIfOwnedBy(seq)
                    clearActivityIfOwnedBy(seq)
                    completeSend(seq, SendCompletion(emptyList(), false)).appended
                }
                if (appended && cache != null) {
                    withContext(NonCancellable) {
                        saveCache()
                    }
                }
            }
            locked {
                cancelledSendSeqs.remove(seq)
                sending--
                if (sending == 0) {
                    partialAnswer = ""
                    partialOwnerSeq = null
                    // A failed send re-applies the remote turn's activity; keep it visible.
                    if (!pendingElsewhere) {
                        activity = null
                        activityOwnerSeq = null
                    }
                    cancelledInboxIds.clear()
                }
            }
            changed()
        }
    }

    private fun removeOptimistic(localId: String) {
        locked {
            val current = messages.orEmpty()
            val updated = current.filterNot { it.localId == localId }
            if (updated != current) messages = updated
        }
    }

    private fun isOptimistic(message: Message): Boolean =
        message.state != null && message.state != MessageState.Delivered

    /**
     * Rebuilds the list from [mergedConfirmed] and the optimistic bubbles history still
     * has not matched, keeping each one in its previous slot relative to the confirmed
     * messages instead of moving it to the tail.
     */
    private fun mergeOptimistic(
        previous: List<Message>,
        mergedConfirmed: List<Message>,
        incoming: List<Message>,
        confirmed: List<Message>,
    ): List<Message> {
        val kept = remainingOptimistic(previous, incoming, confirmed)
        if (kept.isEmpty()) return mergedConfirmed
        val keptIds = kept.mapNotNull { it.localId }.toSet()
        val placed = previous.filter { message ->
            val localId = message.localId
            localId != null && localId in keptIds
        }
        if (placed.size != kept.size) return mergedConfirmed + kept
        val anchors = mutableMapOf<String, Message?>()
        var nextConfirmed: Message? = null
        for (message in previous.asReversed()) {
            if (isOptimistic(message)) {
                message.localId?.let { anchors[it] = nextConfirmed }
            } else {
                nextConfirmed = message
            }
        }
        val result = mergedConfirmed.toMutableList()
        for (optimistic in placed) {
            val anchor = optimistic.localId?.let { anchors[it] }
            val index = if (anchor == null) -1 else result.indexOfFirst { sameMessage(anchor, it) }
            if (index >= 0) result.add(index, optimistic) else result.add(optimistic)
        }
        return result
    }

    private fun remainingOptimistic(
        current: List<Message>,
        incoming: List<Message>,
        confirmed: List<Message>,
    ): List<Message> {
        val optimistic = current.filter(::isOptimistic)
        if (optimistic.isEmpty()) return emptyList()
        val confirmedLastTime = confirmed.maxOfOrNull { it.time } ?: 0L
        val keep = MutableList(optimistic.size) { true }
        val pool = incoming.toMutableList()
        // Identity match (id, provisional, role/time): history is authoritative.
        for ((index, message) in optimistic.withIndex()) {
            if (message.state == MessageState.Failed) {
                // A failed send never reached the bridge and disappears on reload.
                keep[index] = false
                continue
            }
            val match = pool.indexOfFirst { sameMessage(message, it) }
            if (match >= 0) {
                pool.removeAt(match)
                keep[index] = false
            }
        }
        val available = pool.filter { candidate ->
            candidate.role == "user" &&
                candidate.time >= confirmedLastTime &&
                confirmed.none { sameMessage(it, candidate) }
        }.toMutableList()
        // A sending bubble has no accepted id/time yet. Match it by text first, then
        // the remaining newer user candidates one by one (a voice message stores the
        // transcript instead of the optimistic "Voice message" text).
        for ((index, message) in optimistic.withIndex()) {
            if (!keep[index] || message.state != MessageState.Sending) continue
            val match = available.indexOfFirst {
                it.role == message.role && it.text.trim() == message.text.trim()
            }
            if (match >= 0) {
                available.removeAt(match)
                keep[index] = false
            }
        }
        for ((index, message) in optimistic.withIndex()) {
            if (!keep[index] || message.state != MessageState.Sending) continue
            if (available.isNotEmpty()) {
                available.removeAt(0)
                keep[index] = false
            }
        }
        return optimistic.filterIndexed { index, _ -> keep[index] }
    }

    /**
     * Appends completed sends in local send order, so a burst shares the turn in the
     * order the user sent it no matter which HTTP poll finishes first. Reports the
     * assistant answer only when [seq]'s own completion was appended now.
     */
    private fun completeSend(seq: Long, completion: SendCompletion): AppendedSend = locked {
        activeSends.removeAll { it.seq == seq }
        sendCompletions[seq] = completion
        var appended = false
        var answer: Message? = null
        while (true) {
            val nextActive = activeSends.minOfOrNull { it.seq }
            val nextDone = sendCompletions.keys.minOrNull() ?: break
            if (nextActive != null && nextActive < nextDone) break
            val done = sendCompletions.remove(nextDone) ?: break
            if (done.successful) unreachable = false
            if (done.messages.isNotEmpty()) {
                messages = applyCompletion(nextDone, done.messages, done.baseline)
                appended = true
            }
            if (nextDone == seq) answer = done.answer
        }
        AppendedSend(appended, answer)
    }

    /**
     * Replaces this send's optimistic bubble in place (history order stays stable), then
     * appends the rest (the assistant answer) matching by id, an exact copy, or a
     * continuation. A copy from the pre-send [baseline] is never replaced, so repeated
     * identical turns with a reused timestamp append as separate turns.
     */
    private fun applyCompletion(
        seq: Long,
        sent: List<Message>,
        baseline: List<Message>,
    ): List<Message> {
        val local = optimisticId(seq)
        var result = messages.orEmpty()
        var rest = sent
        val index = result.indexOfFirst { it.localId == local }
        if (index >= 0 && sent.isNotEmpty()) {
            val incoming = sent.first()
            val bubble = result[index]
            result = result.toMutableList().also { list ->
                list[index] = incoming.copy(
                    text = incoming.text.ifBlank { bubble.text },
                    id = incoming.id ?: bubble.id,
                    time = if (incoming.time != 0L) incoming.time else bubble.time,
                    page = incoming.page ?: bubble.page,
                    localId = null,
                )
            }
            rest = sent.drop(1)
        }
        return appendSent(result, rest, baseline)
    }

    private fun Throwable?.isTurnConflict(): Boolean =
        this is BridgeResponseException && status == 409

    /**
     * Appends sent messages, keeping exact repeats only once: several sends can
     * return the same combined turn, while distinct turns may reuse a timestamp.
     * A copy is matched by bridge id when the reply carries one, otherwise only a
     * copy that arrived after [baseline] (a concurrent history refresh) may be
     * replaced; an older identical turn with a reused timestamp is kept and the new
     * turn is appended.
     */
    private fun appendSent(
        known: List<Message>,
        sent: List<Message>,
        baseline: List<Message> = emptyList(),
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

    private suspend fun saveCache() {
        val store = cache ?: return
        // Optimistic copies are not stored; the next load reconciles from history.
        val snapshot = locked<ChatCache?> {
            val current = messages?.filterNot(::isOptimistic)
            if (current == null) null else ChatCache(historyHash, current, olderNext, olderExhausted)
        } ?: return
        withContext(ioDispatcher) {
            runCatching { store.save(sessionId, snapshot) }
        }
    }
}
