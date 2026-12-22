package de.hohlbein.agenteverywhere.shared

/** What the phone chat renders from the shared conversation state. */
data class PhoneChatUi(
    val messages: List<Message> = emptyList(),
    val loading: Boolean = true,
    val waiting: Boolean = false,
    val error: String? = null,
    val bridgeOffline: Boolean = false,
    val canSend: Boolean = false,
    val page: String? = null,
    val activity: ActivityState = ActivityState.None,
    val hasMoreOlder: Boolean = false,
    val loadingOlder: Boolean = false,
)

fun phoneChatUi(state: ChatState, input: String, page: String? = null): PhoneChatUi =
    phoneChatUi(phoneChatMessages(state), state, input, page)

/** Converts the history once so callers can remember it across input changes. */
fun phoneChatMessages(state: ChatState): List<Message> {
    val partial = state.partialAnswer
        .takeIf { state.waiting && it.isNotBlank() }
        ?.let { Message(role = "assistant", text = it) }
    val messages = if (partial == null) state.messages.orEmpty() else state.messages.orEmpty() + partial
    return messages.filter { it.text.isNotBlank() }
}

fun phoneChatUi(
    messages: List<Message>,
    state: ChatState,
    input: String,
    page: String? = null,
): PhoneChatUi =
    PhoneChatUi(
        messages = messages,
        // Cached messages stay visible while the hash check runs; no empty loading screen.
        loading = state.messages == null,
        waiting = state.waiting,
        // An unreachable bridge belongs in the status indicator, not an error row.
        error = state.error?.takeIf { !state.unreachable },
        bridgeOffline = state.unreachable,
        canSend = !state.loading && input.isNotBlank(),
        page = page?.trim()?.takeIf { it.isNotEmpty() },
        activity = state.activityState,
        hasMoreOlder = state.hasMoreOlder,
        loadingOlder = state.loadingOlder,
    )

/** Sender label shown above a chat message. */
fun messageSenderLabel(role: String, agent: String?, kind: SessionKind): String {
    if (role == "user") return "Me"
    if (kind == SessionKind.FACTORY) return "Factory"
    val name = agent?.trim()?.lowercase().orEmpty()
    return when (name) {
        "factory" -> "Factory"
        "work" -> "Work"
        "decision" -> "Decision"
        "", "general" -> when (kind) {
            SessionKind.WORK -> "Work"
            SessionKind.DECISION -> "Decision"
            SessionKind.FACTORY -> "Factory"
            SessionKind.GENERAL -> "Agent"
        }
        else -> name.substring(0, 1).uppercase() + name.substring(1)
    }
}

/** Keeps the failed text when the user typed a draft while the turn was pending. */
fun restoreFailedSend(failed: String, draft: String): String =
    if (draft.isBlank()) failed else failed + " " + draft.trimStart()

/** Overlay host state for a session's HTML or Lavish page. */
data class PageOverlayState(val page: String? = null) {
    val isOpen: Boolean get() = page != null

    fun open(page: String?): PageOverlayState {
        val trimmed = page?.trim()
        return if (trimmed.isNullOrEmpty()) this else copy(page = trimmed)
    }

    fun close(): PageOverlayState = copy(page = null)
}
