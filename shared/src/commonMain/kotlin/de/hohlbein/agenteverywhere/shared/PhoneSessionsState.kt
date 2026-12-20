package de.hohlbein.agenteverywhere.shared

/**
 * Phone session list and new-session flow.
 *
 * `sessions == null` means the first load has not finished yet. A successful load of an
 * empty list sets [createDirectly], so the screen calls `createSession` once without a
 * title prompt. A failed creation clears [creating] and keeps [createError] for a retry.
 * [refreshing] is true only for a load started by an explicit pull gesture and clears
 * when that load finishes, so automatic reloads never show the pull-to-refresh spinner.
 */
data class PhoneSessionsState(
    val sessions: List<Session>? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadError: String? = null,
    val creating: Boolean = false,
    val createError: String? = null,
    val openedSessionId: String? = null,
    val loaded: Boolean = false,
    val unreachable: Boolean = false,
    val pendingDeleteId: String? = null,
    val deletingSessionId: String? = null,
    val deleteError: String? = null,
) {
    val hasNewSessionRow: Boolean get() = !sessions.isNullOrEmpty()

    val createDirectly: Boolean
        get() = loaded &&
            !loading &&
            !unreachable &&
            loadError == null &&
            sessions?.isEmpty() == true &&
            !creating &&
            createError == null &&
            openedSessionId == null

    fun startLoad(fromPull: Boolean = false): PhoneSessionsState =
        copy(
            loading = true,
            refreshing = refreshing || fromPull,
            loadError = null,
            createError = null,
            deleteError = null,
            unreachable = false,
        )

    fun loaded(list: List<Session>): PhoneSessionsState = copy(
        sessions = list,
        loading = false,
        refreshing = false,
        loadError = null,
        createError = null,
        deleteError = null,
        loaded = true,
        unreachable = false,
    )

    fun loadFailed(message: String, unreachable: Boolean = false): PhoneSessionsState = copy(
        loading = false,
        refreshing = false,
        loaded = false,
        unreachable = unreachable,
        loadError = if (unreachable) null else message,
    )

    fun startCreate(): PhoneSessionsState =
        copy(creating = true, createError = null, unreachable = false)

    fun createFailed(message: String, unreachable: Boolean = false): PhoneSessionsState =
        copy(creating = false, createError = message, unreachable = unreachable)

    fun created(session: Session): PhoneSessionsState = copy(
        sessions = sessions.orEmpty().let { list ->
            if (list.any { it.id == session.id }) list else list + session
        },
        loading = false,
        refreshing = false,
        loadError = null,
        creating = false,
        createError = null,
        openedSessionId = session.id,
        loaded = true,
        unreachable = false,
    )

    fun openedSessionHandled(): PhoneSessionsState =
        copy(openedSessionId = null)

    fun requestDelete(sessionId: String): PhoneSessionsState =
        copy(pendingDeleteId = sessionId, deleteError = null)

    fun cancelDelete(): PhoneSessionsState =
        copy(pendingDeleteId = null)

    fun startDelete(sessionId: String): PhoneSessionsState = copy(
        pendingDeleteId = null,
        deletingSessionId = sessionId,
        deleteError = null,
        unreachable = false,
    )

    fun deleted(sessionId: String): PhoneSessionsState = copy(
        sessions = sessions?.filterNot { it.id == sessionId },
        deletingSessionId = null,
        deleteError = null,
        unreachable = false,
    )

    fun deleteFailed(message: String, unreachable: Boolean = false): PhoneSessionsState = copy(
        deletingSessionId = null,
        deleteError = if (unreachable) null else message,
        unreachable = unreachable,
    )

    fun find(sessionId: String?): Session? =
        sessions?.firstOrNull { it.id == sessionId }
}

const val NO_MESSAGES_PREVIEW = "No messages yet"

/** Newest non-blank message, used as the one-line preview in a phone session row. */
fun latestMessagePreview(messages: List<Message>): String? =
    messages.lastOrNull { it.text.isNotBlank() }
        ?.text
        ?.let(::singleLinePreview)
        ?.takeIf { it.isNotEmpty() }
