package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SESSION_LIMIT = 10
private const val HISTORY_LIMIT = 5
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"
private const val DELETE_ERROR = "Could not delete the session"

/**
 * Session list flow shared by the phone and desktop screens.
 *
 * A reload requested while a fetch is in flight is queued and the in-flight
 * response is discarded, so a deleted row cannot come back.
 */
class SessionsFlow(
    private val client: BridgeClient,
    private val channel: String,
    private val device: String? = null,
    private val scope: CoroutineScope,
    private val onState: (PhoneSessionsState) -> Unit = {},
    private val onOpen: (Session) -> Unit = {},
    private val cache: ChatCacheStore? = null,
) {
    var state: PhoneSessionsState = PhoneSessionsState()
        private set
    private var loadInFlight = false
    private var reloadPending = false
    private var generation = 0

    private fun update(next: PhoneSessionsState) {
        state = next
        onState(next)
    }

    fun load() {
        if (loadInFlight) {
            reloadPending = true
            return
        }
        loadInFlight = true
        generation++
        update(state.startLoad())
        val firstGeneration = generation
        scope.launch {
            var currentGeneration = firstGeneration
            while (true) {
                val result = withContext(ioDispatcher) {
                    runCatching { client.sessions(limit = SESSION_LIMIT) }
                }
                if (reloadPending) {
                    reloadPending = false
                    currentGeneration = ++generation
                    update(state.startLoad())
                    continue
                }
                if (currentGeneration != generation) return@launch
                val sessions = result.getOrElse {
                    update(
                        state.loadFailed(
                            message = it.message ?: LOAD_ERROR,
                            unreachable = it.isBridgeUnreachable(),
                        ),
                    )
                    loadInFlight = false
                    return@launch
                }
                update(state.loaded(sessions))
                loadInFlight = false
                loadPreviews(currentGeneration)
                return@launch
            }
        }
    }

    // Rows appear after the list request; one aggregate request fills every preview.
    private fun loadPreviews(currentGeneration: Int) {
        scope.launch {
            val previews = withContext(ioDispatcher) {
                runCatching {
                    client.sessionsWithMessages(
                        limit = SESSION_LIMIT,
                        historyLimit = HISTORY_LIMIT,
                    )
                }.getOrNull()
            }
            if (currentGeneration == generation && previews != null) {
                update(state.previewsLoaded(previews))
            }
        }
    }

    fun create() {
        if (state.creating) return
        update(state.startCreate())
        scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    client.createSession(title = "", channel = channel, device = device)
                }
            }
            result.onSuccess { id ->
                val session = Session(id = id, title = "")
                update(state.created(session).openedSessionHandled())
                // A list fetch already in flight predates the new session; discard it.
                if (loadInFlight) reloadPending = true
                onOpen(session)
            }.onFailure {
                update(
                    state.createFailed(
                        message = it.message ?: CREATE_ERROR,
                        unreachable = it.isBridgeUnreachable(),
                    ),
                )
            }
        }
    }

    fun requestDelete(sessionId: String) {
        if (state.deletingSessionId == null) update(state.requestDelete(sessionId))
    }

    fun cancelDelete() {
        if (state.deletingSessionId == null) update(state.cancelDelete())
    }

    fun confirmDelete() {
        val sessionId = state.pendingDeleteId ?: return
        if (state.deletingSessionId != null) return
        update(state.startDelete(sessionId))
        scope.launch {
            val result = withContext(ioDispatcher) {
                val deleted = runCatching { client.deleteSession(sessionId) }
                if (deleted.isSuccess) runCatching { cache?.remove(sessionId) }
                deleted
            }
            result.onSuccess {
                update(state.deleted(sessionId))
                load()
            }.onFailure {
                update(
                    state.deleteFailed(
                        message = it.message ?: DELETE_ERROR,
                        unreachable = it.isBridgeUnreachable(),
                    ),
                )
            }
        }
    }
}
