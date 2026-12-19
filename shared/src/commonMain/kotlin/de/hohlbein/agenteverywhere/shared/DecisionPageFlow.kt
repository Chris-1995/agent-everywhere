package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Card load and send flow shared by the phone and desktop decision pages.
 */
class DecisionPageFlow(
    private val client: BridgeClient,
    private val sessionId: String?,
    private val scope: CoroutineScope,
    private val onChange: () -> Unit = {},
) {
    var state: DecisionPageState = DecisionPageState.Loading
        private set
    var loaded: Boolean = false
        private set
    var unreachable: Boolean = false
        private set
    var loading: Boolean = true
        private set
    private var loadInFlight = false

    fun load() {
        if (loadInFlight) return
        loadInFlight = true
        val id = sessionId
        if (id == null) {
            state = DecisionPageState.Failed("No session")
            loading = false
            loaded = false
            unreachable = false
            loadInFlight = false
            onChange()
            return
        }
        val keepSelected = (state as? DecisionPageState.Open)?.selected.orEmpty()
        loading = true
        unreachable = false
        state = DecisionPageState.Loading
        onChange()
        scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { client.card(id) }
            }
            result.fold(
                onSuccess = { card ->
                    state = DecisionPageState.loaded(card, keepSelected)
                    loaded = true
                    unreachable = false
                },
                onFailure = { error ->
                    val down = error.isBridgeUnreachable()
                    unreachable = down
                    loaded = false
                    state = DecisionPageState.Failed(
                        if (down) "" else "Could not load the card",
                    )
                },
            )
            loading = false
            loadInFlight = false
            onChange()
        }
    }

    fun select(questionId: String, optionId: String) {
        val open = state as? DecisionPageState.Open ?: return
        state = open.select(questionId, optionId)
        onChange()
    }

    fun send(action: DecisionAction) {
        val open = state as? DecisionPageState.Open ?: return
        val id = sessionId ?: return
        if (open.sending != null || open.answers.isEmpty()) return
        val started = open.startSending(action)
        state = started
        onChange()
        scope.launch {
            val next = withContext(ioDispatcher) {
                runCatching {
                    started.send(id, action) { session, questionId, optionId, end ->
                        client.decision(session, questionId, optionId, end)
                    }
                }
            }
            state = next.fold(
                onSuccess = {
                    unreachable = false
                    loaded = true
                    it
                },
                onFailure = { error ->
                    val down = error.isBridgeUnreachable()
                    unreachable = down
                    if (down) {
                        started.copy(sending = null, error = null)
                    } else {
                        started.failed()
                    }
                },
            )
            onChange()
        }
    }
}
