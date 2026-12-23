package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.lavishPageUrl

// A car session starts on the car channel and the Android Auto head unit; the title stays
// empty so opencode names it from the conversation.
fun createCarSession(client: BridgeClient): String =
    client.createSession(
        title = "",
        channel = "car",
        device = "android-auto",
        agent = "general",
    )

data class CarSessionsState(
    val sessions: List<Session>? = null,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val unreachable: Boolean = false,
    val error: String? = null,
    val creating: Boolean = false,
    val createError: String? = null,
    val pendingDelete: Session? = null,
) {
    fun loadStarted(): CarSessionsState = copy(
        loading = true,
        error = null,
        createError = null,
        unreachable = false,
    )

    fun loaded(list: List<Session>): CarSessionsState = copy(
        sessions = list,
        loading = false,
        loaded = true,
        unreachable = false,
        error = null,
        createError = null,
    )

    fun loadFailed(
        message: String,
        unreachable: Boolean,
        cached: List<Session> = emptyList(),
    ): CarSessionsState = copy(
        sessions = sessions ?: cached.ifEmpty { emptyList() },
        loading = false,
        loaded = false,
        unreachable = unreachable,
        error = if (unreachable) null else message,
    )

    fun startCreate(): CarSessionsState =
        copy(creating = true, createError = null, unreachable = false)

    fun createFailed(message: String, unreachable: Boolean = false): CarSessionsState = copy(
        creating = false,
        createError = message,
        unreachable = unreachable,
    )

    fun created(session: Session): CarSessionsState = copy(
        sessions = sessions.orEmpty().let { list ->
            if (list.any { it.id == session.id }) list else list + session
        },
        creating = false,
        createError = null,
        unreachable = false,
    )

    /** Adds a session picked via Add Existing or refreshes one already in the local list. */
    fun withSession(session: Session): CarSessionsState = copy(
        sessions = sessions.orEmpty().let { list ->
            if (list.any { it.id == session.id }) {
                list.map { existing ->
                    if (existing.id == session.id) {
                        existing.copy(
                            title = session.title.ifBlank { existing.title },
                            kind = session.kind,
                            page = session.lavishPageUrl() ?: existing.page,
                            pages = session.pages.ifEmpty { existing.pages },
                            updated = if (session.updated > 0) session.updated else existing.updated,
                            messages = session.messages.ifEmpty { existing.messages },
                        )
                    } else {
                        existing
                    }
                }
            } else {
                list + session
            }
        },
        loading = false,
        loaded = true,
        unreachable = false,
        error = null,
        createError = null,
    )

    fun requestDelete(session: Session): CarSessionsState =
        copy(pendingDelete = session)

    fun cancelDelete(): CarSessionsState =
        copy(pendingDelete = null)

    fun deleted(sessionId: String): CarSessionsState = copy(
        sessions = sessions.orEmpty().filterNot { it.id == sessionId },
        pendingDelete = null,
        unreachable = false,
    )
}
