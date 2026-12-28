package de.hohlbein.agenteverywhere.shared

/** What the phone chat renders from the shared conversation state. */
data class PhoneChatUi(
    val messages: List<Message> = emptyList(),
    val loading: Boolean = true,
    val waiting: Boolean = false,
    val error: String? = null,
    val bridgeOffline: Boolean = false,
    val canSend: Boolean = false,
    val activity: ActivityState = ActivityState.None,
    val hasMoreOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val pending: List<PendingMessage> = emptyList(),
)

fun phoneChatUi(state: ChatState, input: String): PhoneChatUi =
    phoneChatUi(phoneChatMessages(state), state, input)

/** Converts the history once so callers can remember it across input changes. */
fun phoneChatMessages(state: ChatState): List<Message> = chatMessages(state)

/**
 * Shared chat bubble list for the phone and car: drops blanks, optionally adds the
 * streamed partial answer, and marks stored user bubbles as delivered so every
 * bubble carries exactly one state.
 */
fun chatMessages(state: ChatState, includePartial: Boolean = true): List<Message> {
    val partial = if (includePartial) {
        state.partialAnswer
            .takeIf { state.waiting && it.isNotBlank() }
            ?.let { Message(role = "assistant", text = it) }
    } else {
        null
    }
    val loaded = state.messages.orEmpty()
    val last = loaded.lastOrNull()
    // A history refresh during a turn can already carry the streaming assistant answer.
    // Show newer partial text on that bubble instead of adding a second copy.
    val partialInHistory = partial != null && last != null &&
        last.role == "assistant" && last.text.isNotBlank() &&
        (partial.text.startsWith(last.text) || last.text.startsWith(partial.text))
    val messages = if (partial == null) {
        loaded
    } else if (!partialInHistory) {
        loaded + partial
    } else {
        val previous = last!!
        if (partial.text.length > previous.text.length) {
            loaded.dropLast(1) + previous.copy(text = partial.text)
        } else {
            loaded
        }
    }
    return messages
        .filter { it.text.isNotBlank() }
        .map { message ->
            // A bubble without an optimistic state is a stored, delivered message.
            if (message.role == "user" && message.state == null) {
                message.copy(state = MessageState.Delivered)
            } else {
                message
            }
        }
}

fun messageStateLabel(state: MessageState): String = when (state) {
    MessageState.Sending -> "Sending"
    MessageState.Queued -> "Queued"
    MessageState.Delivered -> "Delivered"
    MessageState.Failed -> "Failed"
}

fun phoneChatUi(
    messages: List<Message>,
    state: ChatState,
    input: String,
): PhoneChatUi =
    PhoneChatUi(
        messages = messages,
        // Cached messages stay visible while the hash check runs; no empty loading screen.
        loading = state.messages == null,
        waiting = state.waiting,
        // An unreachable bridge belongs in the status indicator, not an error row.
        error = state.error?.takeIf { !state.unreachable },
        bridgeOffline = state.unreachable,
        // A running turn never blocks the composer; a history reload does, so a send
        // cannot race the fetched merge and land before older messages.
        canSend = state.messages != null && !state.reloading && input.isNotBlank(),
        activity = state.activityState,
        hasMoreOlder = state.hasMoreOlder,
        loadingOlder = state.loadingOlder,
        pending = state.pending,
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

const val PAGE_LOAD_ERROR = "Could not load page"

enum class PageOverlayStatus { Loading, Loaded, Failed }

/** Overlay host state for a session's HTML or Lavish page. */
data class PageOverlayState(
    val page: String? = null,
    val title: String = "",
    val status: PageOverlayStatus = PageOverlayStatus.Loading,
    val error: String? = null,
) {
    val isOpen: Boolean get() = page != null

    fun open(page: String?, title: String = ""): PageOverlayState {
        val trimmed = page?.trim()
        return if (trimmed.isNullOrEmpty()) {
            this
        } else {
            PageOverlayState(page = trimmed, title = title.trim())
        }
    }

    fun loaded(): PageOverlayState =
        if (isOpen) copy(status = PageOverlayStatus.Loaded, error = null) else this

    fun failed(message: String?): PageOverlayState =
        if (isOpen) {
            copy(
                status = PageOverlayStatus.Failed,
                error = message?.trim()?.takeIf { it.isNotEmpty() } ?: PAGE_LOAD_ERROR,
            )
        } else {
            this
        }

    fun retry(): PageOverlayState =
        if (isOpen) copy(status = PageOverlayStatus.Loading, error = null) else this

    fun close(): PageOverlayState = PageOverlayState()
}
