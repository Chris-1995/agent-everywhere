package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SESSION_LIMIT = 10
private const val HISTORY_LIMIT = 5
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"

/**
 * Session list flow shared by the phone and desktop screens over the device-local chat list.
 *
 * The list holds only chats opened, created or added on this device. A reload requested
 * while a fetch is in flight is queued and the in-flight response is discarded, so a
 * removed row cannot come back. Deleting and Remove from list only change the local list;
 * server sessions are never deleted from the app.
 */
class SessionsFlow(
    private val client: BridgeClient,
    private val channel: String,
    private val device: String? = null,
    private val scope: CoroutineScope,
    private val onState: (PhoneSessionsState) -> Unit = {},
    private val onOpen: (Session) -> Unit = {},
    private val cache: ChatCacheStore? = null,
    private val localList: ChatListStore = InMemoryChatListStore(),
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

    private fun storedEntries(): List<ChatListEntry> =
        runCatching { localList.load() }.getOrDefault(emptyList())

    private fun persist(entries: List<ChatListEntry>) {
        runCatching { localList.save(entries) }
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
                val local = withContext(ioDispatcher) { storedEntries() }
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
                            cached = local.toSessions(previous = state.sessions.orEmpty()),
                        ),
                    )
                    loadInFlight = false
                    return@launch
                }
                if (local.isEmpty()) {
                    update(state.loaded(emptyList()))
                    loadInFlight = false
                    return@launch
                }
                val refreshed = local.refreshFrom(sessions)
                withContext(ioDispatcher) { persist(refreshed) }
                update(
                    state.loaded(
                        refreshed.toSessions(
                            serverSessions = sessions,
                            previous = state.sessions.orEmpty(),
                        ),
                    ),
                )
                loadInFlight = false
                loadPreviews(currentGeneration)
                return@launch
            }
        }
    }

    // Rows appear after the list request; one aggregate request fills every preview.
    private fun loadPreviews(currentGeneration: Int) {
        scope.launch {
            if (withContext(ioDispatcher) { storedEntries().isEmpty() }) return@launch
            if (currentGeneration != generation) return@launch
            val previews = withContext(ioDispatcher) {
                runCatching {
                    client.sessionsWithMessages(
                        limit = SESSION_LIMIT,
                        historyLimit = HISTORY_LIMIT,
                    )
                }.getOrNull()
            }
            if (previews == null || currentGeneration != generation) return@launch
            withContext(ioDispatcher) {
                persist(storedEntries().refreshFrom(previews))
            }
            update(state.previewsLoaded(previews))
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
                persist(storedEntries().withSession(session))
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

    /** Opening a session (a row, a notification or a deep link) adds it to the local list. */
    fun open(session: Session) {
        persist(storedEntries().withSession(session))
        update(state.withSession(session))
        onOpen(session)
    }

    /** Add Existing adds the chosen server session to the local list and opens it in one step. */
    fun addExisting(session: Session) {
        open(session)
    }

    /** Removes only the device-local list entry; the server session is never touched. */
    fun removeFromList(sessionId: String) {
        persist(storedEntries().withoutSession(sessionId))
        runCatching { cache?.remove(sessionId) }
        update(state.deleted(sessionId))
    }

    fun requestDelete(sessionId: String) {
        if (state.pendingDeleteId == null) update(state.requestDelete(sessionId))
    }

    fun cancelDelete() {
        if (state.pendingDeleteId != null) update(state.cancelDelete())
    }

    fun confirmDelete() {
        val sessionId = state.pendingDeleteId ?: return
        removeFromList(sessionId)
    }
}
