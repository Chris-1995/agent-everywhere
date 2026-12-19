package de.hohlbein.agenteverywhere.shared

/**
 * Phone session list and new-session flow.
 *
 * `sessions == null` means the first load has not finished yet. A successful load of an
 * empty list sets [createDirectly], so the screen calls `createSession` once without a
 * title prompt. A failed creation clears [creating] and keeps [createError] for a retry.
 */
data class PhoneSessionsState(
    val sessions: List<Session>? = null,
    val loading: Boolean = true,
    val loadError: String? = null,
    val creating: Boolean = false,
    val createError: String? = null,
    val openedSessionId: String? = null,
) {
    val hasNewSessionRow: Boolean get() = !sessions.isNullOrEmpty()

    val createDirectly: Boolean
        get() = !loading &&
            loadError == null &&
            sessions?.isEmpty() == true &&
            !creating &&
            createError == null &&
            openedSessionId == null

    fun startLoad(): PhoneSessionsState =
        copy(loading = true, loadError = null, createError = null)

    fun loaded(list: List<Session>): PhoneSessionsState =
        copy(sessions = list, loading = false, loadError = null, createError = null)

    fun loadFailed(message: String): PhoneSessionsState =
        copy(loading = false, loadError = message)

    fun startCreate(): PhoneSessionsState =
        copy(creating = true, createError = null)

    fun createFailed(message: String): PhoneSessionsState =
        copy(creating = false, createError = message)

    fun created(session: Session): PhoneSessionsState = copy(
        sessions = sessions.orEmpty().let { list ->
            if (list.any { it.id == session.id }) list else list + session
        },
        loading = false,
        loadError = null,
        creating = false,
        createError = null,
        openedSessionId = session.id,
    )

    fun openedSessionHandled(): PhoneSessionsState =
        copy(openedSessionId = null)

    fun find(sessionId: String?): Session? =
        sessions?.firstOrNull { it.id == sessionId }
}
