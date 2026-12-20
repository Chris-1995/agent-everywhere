package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.Session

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
    val deleting: Boolean = false,
    val deleteError: String? = null,
) {
    val createDirectly: Boolean
        get() = loaded &&
            !loading &&
            sessions?.isEmpty() == true &&
            !creating &&
            createError == null

    fun loadStarted(): CarSessionsState = copy(
        loading = true,
        error = null,
        createError = null,
        deleteError = null,
        unreachable = false,
    )

    fun loaded(list: List<Session>): CarSessionsState = copy(
        sessions = list,
        loading = false,
        loaded = true,
        unreachable = false,
        error = null,
        createError = null,
        deleteError = null,
    )

    fun loadFailed(message: String, unreachable: Boolean): CarSessionsState = copy(
        sessions = sessions ?: emptyList(),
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

    fun requestDelete(session: Session): CarSessionsState =
        copy(pendingDelete = session, deleteError = null)

    fun cancelDelete(): CarSessionsState =
        copy(pendingDelete = null, deleteError = null)

    fun startDelete(): CarSessionsState = copy(
        deleting = true,
        deleteError = null,
        unreachable = false,
    )

    fun deleted(sessionId: String): CarSessionsState = copy(
        sessions = sessions.orEmpty().filterNot { it.id == sessionId },
        pendingDelete = null,
        deleting = false,
        deleteError = null,
        unreachable = false,
    )

    fun deleteFailed(message: String, unreachable: Boolean = false): CarSessionsState = copy(
        deleting = false,
        deleteError = if (unreachable) null else message,
        unreachable = unreachable,
    )
}
