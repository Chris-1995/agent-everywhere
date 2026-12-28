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
    )
    private data class AppendedSend(val appended: Boolean, val answer: Message?)
    private var sendSeqCounter = 0L
    private val activeSends = mutableListOf<ActiveSend>()
    private val sendCompletions = mutableMapOf<Long, SendCompletion>()
    private val cancelledSendSeqs = mutableSetOf<Long>()
    // Inbox item ids cancelled while a send is in flight; the steered reply carries the
    // same opencode user message id and matches authoritatively.
    private val cancelledInboxIds = mutableSetOf<String>()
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
            val synced = HistorySync.apply(update, currentCache())
            messages = synced.messages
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
        // Apply a pending turn before notifying so listeners (and the poll loop)
        // see a turn that is already running elsewhere on the first load.
        if (result.isSuccess) {
            if (!waiting) applyPending(pendingTurnOrNull())
            notifyChanged()
            withContext(ioDispatcher) { saveCache() }
        } else {
            if (!waiting) applyPending(null)
            notifyChanged()
        }
    }

    private fun currentCache(): ChatCache =
        ChatCache(historyHash, messages.orEmpty(), olderNext, olderExhausted)

    /** Loads the next older page, prepends it without duplicates, and saves the cache. */
    suspend fun loadOlder(): Boolean {
        if (loadingOlder || !hasMoreOlder || messages == null) return false
        loadingOlder = true
        notifyChanged()
        val current = messages.orEmpty()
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
                val withOlder = mergeOlderMessages(messages.orEmpty(), page.older)
                messages = mergeChatMessages(withOlder, page.newer)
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
        if (pending != null) {
            activity = pending.activity
            activityOwnerSeq = null
        } else if (activityOwnerSeq == null || activeSends.none { it.seq == activityOwnerSeq }) {
            activity = null
            activityOwnerSeq = null
        }
    }

    private fun clearPartialIfOwnedBy(seq: Long) {
        if (partialOwnerSeq == seq) {
            partialAnswer = ""
            partialOwnerSeq = null
        }
    }

    private fun clearActivityIfOwnedBy(seq: Long) {
        if (activityOwnerSeq == seq) {
            activity = null
            activityOwnerSeq = null
        }
    }

    /** Re-checks a turn started elsewhere; reloads history once it ends. */
    suspend fun refreshPending() {
        if (waiting) return
        val result = withContext(ioDispatcher) {
            runCatching { client.pendingTurn(sessionId) }
        }
        // A send started while pendingTurn was in flight must not have its history
        // reload race this refresh; the next poll picks the ended turn up.
        if (waiting) return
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

    /** Reads the undelivered prompts from the bridge; a failure keeps the last list. */
    suspend fun refreshInbox() {
        val items = withContext(ioDispatcher) {
            runCatching { client.inbox(sessionId) }.getOrNull()
        } ?: return
        pending = items
        notifyChanged()
    }

    /** Drops one pending prompt from opencode's inbox; false keeps it in the list. */
    suspend fun cancelPending(itemId: String): Boolean {
        val item = pending.firstOrNull { it.id == itemId }
        val onlyPending = pending.size == 1
        val result = withContext(ioDispatcher) {
            runCatching { client.cancelInbox(sessionId, itemId) }
        }
        result.exceptionOrNull()?.let { error = it.message ?: FALLBACK_ERROR }
        if (!result.getOrDefault(false)) return false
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
            if (sameTextSends.size == 1) {
                cancelledSendSeqs += sameTextSends.single().seq
            } else if (sameTextSends.isEmpty() && onlyPending) {
                // An audio follow-up has no local transcript to compare; without a reply id
                // (older bridge) match it only when it is the sole pending row.
                val audioSends = activeSends.filter {
                    it.followUp && it.audio && it.seq !in cancelledSendSeqs
                }
                if (audioSends.size == 1) cancelledSendSeqs += audioSends.single().seq
            }
        }
        pending = pending.filterNot { it.id == itemId }
        notifyChanged()
        refreshInbox()
        return true
    }

    private fun consumeCancelledPending(seq: Long): Boolean =
        cancelledSendSeqs.remove(seq)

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

    /** Returns true when the send completed; false when not attempted or not accepted. */
    suspend fun send(text: String, onChanged: () -> Unit = {}): Boolean =
        sendWithOutcome(text, onChanged).handled

    /**
     * Sends a prompt and reports the assistant message this send actually appended.
     * The answer is null while the completion waits behind an earlier send, and for
     * cancelled or failed sends, so callers never report a stale or duplicate answer.
     */
    suspend fun sendWithOutcome(text: String, onChanged: () -> Unit = {}): SendOutcome {
        if (messages == null || text.isBlank()) return SendOutcome(handled = false)
        return sendTurn(text, onChanged) { onPartial, onActivity ->
            sendReply(client, sessionId, text, onPartial, onActivity)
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
        if (messages == null || pcm16Mono16k.isEmpty()) {
            return AudioSendOutcome(AudioSendResult.REFUSED)
        }
        val outcome = sendTurn("", onChanged, audio = true) { onPartial, onActivity ->
            client.sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity)
        }
        return AudioSendOutcome(
            if (outcome.handled) AudioSendResult.SENT else AudioSendResult.FAILED,
            outcome.answer,
        )
    }

    private suspend fun sendTurn(
        sentText: String,
        onChanged: () -> Unit,
        audio: Boolean = false,
        request: ((String) -> Unit, (ToolActivity?) -> Unit) -> Reply,
    ): SendOutcome {
        fun changed() {
            onChanged()
            notifyChanged()
        }
        val seq = ++sendSeqCounter
        val followUp = sending > 0 || pendingElsewhere
        activeSends += ActiveSend(seq, sentText.trim(), followUp, audio)
        sending++
        if (sending == 1) {
            partialAnswer = ""
            partialOwnerSeq = null
            activity = null
            activityOwnerSeq = null
        }
        error = null
        changed()
        var completed = false
        try {
            var result: Result<Reply>? = null
            var conflicts = 0
            while (true) {
                if (sending == 1) {
                    partialAnswer = ""
                    partialOwnerSeq = null
                    activity = null
                    activityOwnerSeq = null
                }
                val attempt = coroutineScope {
                    val updates = Channel<SendUpdate>(Channel.UNLIMITED)
                    val reply = async(ioDispatcher) {
                        runCatching {
                            request(
                                { partial -> updates.trySend(SendUpdate.Partial(partial)) },
                                { activity -> updates.trySend(SendUpdate.Activity(activity)) },
                            )
                        }.also { updates.close() }
                    }
                    for (update in updates) {
                        when (update) {
                            is SendUpdate.Partial -> {
                                // A later send owns the shared preview; a late chunk from
                                // an earlier poll must not overwrite or clear it.
                                val ownedByLater = partialOwnerSeq?.let { it > seq } == true
                                if (!ownedByLater) {
                                    val visible = update.text != partialAnswer
                                    partialAnswer = update.text
                                    partialOwnerSeq = seq
                                    if (visible) changed()
                                }
                            }
                            is SendUpdate.Activity -> {
                                val ownedByLater = activityOwnerSeq?.let { it > seq } == true
                                if (!ownedByLater) {
                                    val visible = update.activity != activity
                                    activity = update.activity
                                    activityOwnerSeq = if (update.activity == null) null else seq
                                    if (visible) changed()
                                }
                            }
                        }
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
            val cancelled = if (finalResult.isSuccess && replyInboxId != null) {
                // The bridge returns the steered prompt's inbox id, so decide by id and
                // ignore any ambiguous text fallback that was recorded at cancel time.
                cancelledSendSeqs.remove(seq)
                cancelledInboxIds.remove(replyInboxId)
            } else {
                consumeCancelledPending(seq)
            }
            if (cancelled) {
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
                val appended = completeSend(seq, SendCompletion(emptyList(), false)).appended
                completed = true
                if (appended && cache != null) {
                    withContext(ioDispatcher) { saveCache() }
                }
                if (!unreachable) refreshInbox()
                return SendOutcome(handled = true)
            }
            val completion = if (finalResult.isSuccess) {
                val reply = finalResult.getOrThrow()
                // Clear only this send's preview/activity; another send polling the next
                // turn keeps its current stream.
                clearPartialIfOwnedBy(seq)
                clearActivityIfOwnedBy(seq)
                applyPending(null)
                val answer = Message("assistant", reply.answer, reply.time, page = reply.page)
                SendCompletion(
                    listOf(reply.user.copy(provisional = true), answer),
                    successful = true,
                    answer = answer,
                )
            } else {
                val failure = finalResult.exceptionOrNull()!!
                if (sending == 1) {
                    partialAnswer = ""
                    partialOwnerSeq = null
                } else {
                    clearPartialIfOwnedBy(seq)
                }
                clearActivityIfOwnedBy(seq)
                val conflict = failure.isTurnConflict()
                // A 409 means the prompt was not accepted this moment; keep remote activity
                // visible and let the caller restore the text without an error row.
                applyPending(if (failure is BridgeResponseException) pendingTurnOrNull() else null)
                if (!conflict) {
                    error = failure.message ?: FALLBACK_ERROR
                    unreachable = failure.isBridgeUnreachable()
                }
                SendCompletion(emptyList(), false)
            }
            val appendedSend = completeSend(seq, completion)
            completed = true
            if (appendedSend.appended && cache != null) {
                // Keep the old hash: the next open fetches the new tail and merges it,
                // including other channels' messages sent around this turn. No hash
                // round trip on the answer/notification path.
                withContext(ioDispatcher) { saveCache() }
            }
            if (!unreachable) refreshInbox()
            return SendOutcome(finalResult.isSuccess, appendedSend.answer)
        } finally {
            if (!completed) {
                clearPartialIfOwnedBy(seq)
                clearActivityIfOwnedBy(seq)
                val appended = completeSend(seq, SendCompletion(emptyList(), false)).appended
                if (appended && cache != null) {
                    withContext(NonCancellable) {
                        withContext(ioDispatcher) { saveCache() }
                    }
                }
            }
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
            changed()
        }
    }

    /**
     * Appends completed sends in local send order, so a burst shares the turn in the
     * order the user sent it no matter which HTTP poll finishes first. Reports the
     * assistant answer only when [seq]'s own completion was appended now.
     */
    private fun completeSend(seq: Long, completion: SendCompletion): AppendedSend {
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
                messages = appendSent(messages.orEmpty(), done.messages)
                appended = true
            }
            if (nextDone == seq) answer = done.answer
        }
        return AppendedSend(appended, answer)
    }

    private fun Throwable?.isTurnConflict(): Boolean =
        this is BridgeResponseException && status == 409

    /**
     * Appends sent messages, keeping exact repeats only once: several sends can
     * return the same combined turn, while distinct turns may reuse a timestamp.
     * A repeat moves to its newest position so an answer stays after the last
     * user message that belongs to it.
     */
    private fun appendSent(known: List<Message>, sent: List<Message>): List<Message> {
        var result = known
        for (message in sent) {
            if (message.text.isBlank()) continue
            result = result.filterNot {
                it.role == message.role && it.time == message.time && it.text == message.text
            } + message
        }
        return result
    }

    private fun saveCache() {
        val store = cache ?: return
        val current = messages ?: return
        runCatching {
            store.save(
                sessionId,
                ChatCache(historyHash, current, olderNext, olderExhausted),
            )
        }
    }
}
