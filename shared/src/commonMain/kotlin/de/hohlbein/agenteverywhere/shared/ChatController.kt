package de.hohlbein.agenteverywhere.shared

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Chat behaviour for one session: conversation state, pending-turn refresh, sending,
 * control-event prompts and model choice. It composes [ChatState] and [ModelPickerFlow]
 * and stays free of Compose, so the behaviour can be unit-tested. State changes from
 * both are forwarded to [addOnChangeListener] callers; there is no revision counter.
 */
class ChatController(
    chat: ChatApi,
    models: ModelApi,
    private val sessionId: String,
    private val scope: CoroutineScope,
    cache: ChatCacheStore? = null,
    modelRecents: ModelRecentsStore? = null,
    onAssistantAnswer: (Message) -> Unit = {},
    onControlEvent: ((MarkdownControlEvent) -> Unit)? = null,
    onChange: () -> Unit = {},
) {
    /** Host callbacks; updated by the screen so they always read the current props. */
    @Volatile
    var onAssistantAnswer: (Message) -> Unit = onAssistantAnswer
    @Volatile
    var onControlEvent: ((MarkdownControlEvent) -> Unit)? = onControlEvent

    private val listeners = mutableListOf(onChange)

    val state: ChatState = ChatState(chat, sessionId, cache)

    private val modelPicker: ModelPickerFlow = ModelPickerFlow(
        client = models,
        sessionId = sessionId,
        scope = scope,
        recents = modelRecents ?: InMemoryModelRecentsStore(),
        onChange = { notifyChanged() },
    )

    val modelState: ModelPickerState get() = modelPicker.state

    private var loadInFlight = false
    private var loadOlderInFlight = false
    private var refreshInFlight = false
    private var inboxInFlight = false
    private var pendingPollJob: Job? = null
    private var lastVpnConnected: Boolean? = null
    private var closed = false

    init {
        state.addOnChangeListener {
            notifyChanged()
            ensurePendingPolling()
        }
    }

    fun addOnChangeListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeOnChangeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyChanged() {
        listeners.toList().forEach { it() }
    }

    /** Stops controller-owned work, like the pending-turn poll, when the screen drops it. */
    fun close() {
        closed = true
        pendingPollJob?.cancel()
        pendingPollJob = null
    }

    /**
     * Starts the first load for this session and arms VPN reconnect handling.
     * Safe to call once when the screen binds to the controller.
     */
    fun start(vpnConnected: Boolean) {
        lastVpnConnected = vpnConnected
        load()
        loadModels()
        scope.launch { refreshInboxLocked() }
    }

    /**
     * Polls a turn that runs here or on another device until it ends, one check at a
     * time; the inbox is refreshed too so pending prompts stay listed while a turn runs.
     */
    private fun ensurePendingPolling() {
        if (closed || (!state.pendingElsewhere && !state.waiting) ||
            pendingPollJob?.isActive == true
        ) {
            return
        }
        pendingPollJob = scope.launch {
            try {
                while (state.pendingElsewhere || state.waiting) {
                    delay(ACTIVITY_POLL_MS)
                    if (!state.pendingElsewhere && !state.waiting) break
                    if (state.pendingElsewhere) refreshPendingLocked()
                    refreshInboxLocked()
                }
            } finally {
                pendingPollJob = null
            }
        }
    }

    private suspend fun refreshPendingLocked() {
        if (refreshInFlight) return
        refreshInFlight = true
        try {
            state.refreshPending()
        } finally {
            refreshInFlight = false
        }
    }

    private suspend fun refreshInboxLocked() {
        if (inboxInFlight) return
        inboxInFlight = true
        try {
            state.refreshInbox()
        } finally {
            inboxInFlight = false
        }
    }

    /** Loads the chat history; a load already in flight wins. */
    fun load() {
        if (loadInFlight) return
        loadInFlight = true
        state.beginLoad()
        scope.launch {
            try {
                state.load()
            } finally {
                loadInFlight = false
            }
        }
    }

    /** Loads the next older page and reports whether a page arrived. */
    fun loadOlder(onFinished: (Boolean) -> Unit = {}) {
        if (loadOlderInFlight) {
            onFinished(false)
            return
        }
        loadOlderInFlight = true
        scope.launch {
            val loaded = try {
                state.loadOlder()
            } finally {
                loadOlderInFlight = false
            }
            onFinished(loaded)
        }
    }

    /**
     * Sends one user message and calls [onResult] when the attempt is handled. A successful
     * turn reports its assistant answer through [onAssistantAnswer]; a failed send leaves
     * the error on [state] and does not report an answer.
     */
    fun send(text: String, onResult: (Boolean) -> Unit = {}) {
        scope.launch {
            val handled = state.send(text)
            if (handled) {
                state.messages?.lastOrNull()
                    ?.takeIf { it.role == "assistant" && it.text.isNotBlank() }
                    ?.let(onAssistantAnswer)
            }
            onResult(handled)
        }
    }

    /** Re-checks a turn started elsewhere; one check at a time. */
    fun refreshPending() {
        if (refreshInFlight) return
        scope.launch { refreshPendingLocked() }
    }

    /**
     * Routes an inline control event. A host handler receives it as is; otherwise a button
     * press becomes a chat message carrying the form state and the button label.
     */
    fun handleControlEvent(
        event: MarkdownControlEvent,
        message: Message,
        controlState: MarkdownControlState,
    ) {
        val handler = onControlEvent
        if (handler != null) {
            handler(event)
            return
        }
        if (event !is MarkdownControlEvent.ButtonPressed) return
        val text = markdownControlPrompt(message.text, controlState, event.label).trim()
        if (text.isEmpty() || state.messages == null) return
        send(text)
    }

    fun loadModels() {
        modelPicker.load()
    }

    fun reloadModelsIfNeeded() {
        modelPicker.reloadIfNeeded()
    }

    fun selectModel(
        model: ModelInfo,
        variant: String? = null,
        onResult: (Boolean) -> Unit = {},
    ) {
        modelPicker.select(model, variant, onResult)
    }

    /**
     * Reacts to VPN state changes: the first value only arms the check, a change back to
     * connected retries an unfinished or unreachable chat and a failed model load.
     */
    fun onVpnChanged(vpnConnected: Boolean) {
        val previous = lastVpnConnected
        lastVpnConnected = vpnConnected
        if (previous == null) {
            if (vpnConnected) modelPicker.reloadIfNeeded()
            return
        }
        if (previous == vpnConnected) return
        val unreachable = state.unreachable || modelPicker.state.unreachable
        if (shouldReloadOnVpnReconnect(vpnConnected, state.loaded, unreachable)) {
            load()
        }
        if (vpnConnected) modelPicker.reloadIfNeeded()
    }
}
