package de.hohlbein.agenteverywhere.shared

enum class DecisionAction { SEND, SEND_AND_END }

sealed interface DecisionPageState {
    data object Loading : DecisionPageState

    data class Closed(val message: String = "This decision is closed") : DecisionPageState

    data class Failed(val message: String) : DecisionPageState

    data class Open(
        val card: DecisionCard,
        val selected: Map<String, String> = emptyMap(),
        val sending: DecisionAction? = null,
        val error: String? = null,
    ) : DecisionPageState {
        val answers: List<Pair<String, String>>
            get() = card.questions.mapNotNull { question ->
                selected[question.id]?.let { option -> question.id to option }
            }

        fun select(questionId: String, optionId: String): Open =
            if (sending != null) {
                this
            } else {
                copy(selected = selected + (questionId to optionId), error = null)
            }

        fun startSending(action: DecisionAction): Open =
            copy(sending = action, error = null)

        fun failed(): Open = copy(sending = null, error = "Could not send the decision")

        fun sent(card: DecisionCard?, action: DecisionAction): DecisionPageState {
            if (action == DecisionAction.SEND_AND_END) return Closed("Decision sent")
            val updated = card ?: this.card.copy(answers = selected)
            if (updated.closed) return Closed()
            return Open(updated, updated.answers, sending = null)
        }
    }

    companion object {
        fun loaded(
            card: DecisionCard?,
            selected: Map<String, String> = emptyMap(),
        ): DecisionPageState {
            if (card == null || card.closed) return Closed()
            val kept = card.questions.mapNotNull { question ->
                selected[question.id]
                    ?.takeIf { optionId -> question.options.any { it.id == optionId } }
                    ?.let { question.id to it }
            }.toMap()
            return Open(card, card.answers + kept)
        }
    }
}

fun DecisionPageState.Open.send(
    sessionId: String,
    action: DecisionAction,
    post: (sessionId: String, questionId: String, optionId: String, end: Boolean) -> DecisionCard?,
): DecisionPageState {
    val pending = answers
    if (pending.isEmpty()) return this
    var latest: DecisionCard? = card
    pending.forEachIndexed { index, (questionId, optionId) ->
        val end = action == DecisionAction.SEND_AND_END && index == pending.lastIndex
        val result = post(sessionId, questionId, optionId, end)
        if (result == null) return DecisionPageState.Closed()
        latest = result
    }
    return sent(latest, action)
}
