package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FALLBACK_ERROR = "Could not reach the bridge"

class DecisionState(
    private val client: BridgeClient,
    private val sessionId: String,
) {
    var card: DecisionCard? = null
        private set
    var loading: Boolean = true
        private set
    var sending: Boolean = false
        private set
    var error: String? = null
        private set
    var unreachable: Boolean = false
        private set
    var loaded: Boolean = false
        private set
    var closed: Boolean = false
        private set
    private var lastAnswer: Pair<String, String>? = null

    val currentAnswer: Pair<String, String>?
        get() = lastAnswer ?: card?.let { open ->
            open.questions.mapNotNull { question ->
                open.answers[question.id]?.let { question.id to it }
            }.lastOrNull()
        }

    val canEnd: Boolean get() = !closed && !sending && currentAnswer != null

    suspend fun load() {
        val result = withContext(Dispatchers.IO) {
            runCatching { client.card(sessionId) }
        }
        result.onSuccess { loadedCard ->
            card = loadedCard
            unreachable = false
            loaded = true
            if (loadedCard == null || loadedCard.closed) {
                closed = true
            } else {
                error = null
            }
        }.onFailure {
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        loading = false
    }

    suspend fun select(questionId: String, optionId: String) {
        if (sending || closed) return
        val open = card ?: return
        if (open.answers.containsKey(questionId)) return
        sending = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching { client.decision(sessionId, questionId, optionId, false) }
        }
        result.onSuccess { updated ->
            if (updated == null) {
                closed = true
            } else {
                card = updated.copy(answers = updated.answers + (questionId to optionId))
                lastAnswer = questionId to optionId
                error = null
            }
            unreachable = false
        }.onFailure {
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        sending = false
    }

    suspend fun sendAndEnd() {
        if (sending || closed) return
        val (questionId, optionId) = currentAnswer ?: return
        sending = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching { client.decision(sessionId, questionId, optionId, true) }
        }
        result.onSuccess { updated ->
            if (updated == null) {
                closed = true
            } else {
                card = updated.copy(answers = updated.answers + (questionId to optionId))
                closed = true
            }
            unreachable = false
        }.onFailure {
            error = it.message ?: FALLBACK_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        sending = false
    }
}
