package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val SESSION_LIMIT = 10
private const val HISTORY_LIMIT = 5
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"

/**
 * Session list flow shared by the phone and desktop screens over the device-local chat list.
 *
 * The list holds only chats opened, created or added on this device. Every read-modify-save
 * of the local list is serialised through [listMutex] and runs on [ioDispatcher], so the UI
 * thread never touches the file and two changes cannot land out of order. Local mutations
 * bump [listGeneration] and an in-flight list fetch is discarded and re-fetched; a reload
 * requested while a fetch is running discards the current response too. Deleting and
 * Remove from list only change the local list; server sessions are never deleted from the
 * app.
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
    private var loadGeneration = 0
    private var listGeneration = 0
    private val listMutex = Mutex()

    private fun update(next: PhoneSessionsState) {
        state = next
        onState(next)
    }

    private fun storedEntries(): List<ChatListEntry> =
        runCatching { localList.load() }.getOrDefault(emptyList())

    private fun persist(entries: List<ChatListEntry>) {
        runCatching { localList.save(entries) }
    }

    /**
     * Runs a local list read-modify-save in call order. Started undispatched so the mutex
     * is acquired or queued before the caller continues; the store calls switch to
     * [ioDispatcher].
     */
    private fun mutateLocalList(transform: (List<ChatListEntry>) -> List<ChatListEntry>) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            listMutex.withLock {
                val current = withContext(ioDispatcher) { storedEntries() }
                val next = transform(current)
                withContext(ioDispatcher) { persist(next) }
            }
        }
    }

    fun load() {
        if (loadInFlight) {
            reloadPending = true
            return
        }
        loadInFlight = true
        val firstLoadGeneration = ++loadGeneration
        update(state.startLoad())
        scope.launch {
            var currentLoadGeneration = firstLoadGeneration
            try {
                while (true) {
                    if (reloadPending) {
                        reloadPending = false
                        currentLoadGeneration = ++loadGeneration
                        update(state.startLoad())
                    }
                    val startListGeneration = listGeneration
                    val result = withContext(ioDispatcher) {
                        runCatching { client.sessions(limit = SESSION_LIMIT) }
                    }
                    if (reloadPending) {
                        reloadPending = false
                        currentLoadGeneration = ++loadGeneration
                        update(state.startLoad())
                        continue
                    }
                    if (currentLoadGeneration != loadGeneration) {
                        update(state.startLoad())
                        continue
                    }
                    if (startListGeneration != listGeneration) {
                        // A create, open or remove landed while the list request ran.
                        update(state.startLoad())
                        continue
                    }
                    val local = listMutex.withLock {
                        if (startListGeneration != listGeneration) {
                            null
                        } else {
                            val current = withContext(ioDispatcher) { storedEntries() }
                            if (startListGeneration != listGeneration) {
                                null
                            } else if (result.isSuccess && current.isNotEmpty()) {
                                val refreshed = current.refreshFrom(result.getOrThrow())
                                withContext(ioDispatcher) { persist(refreshed) }
                                refreshed
                            } else {
                                current
                            }
                        }
                    }
                    if (local == null || startListGeneration != listGeneration || reloadPending) {
                        update(state.startLoad())
                        continue
                    }
                    val sessions = result.getOrNull()
                    if (sessions == null) {
                        val error = result.exceptionOrNull()!!
                        update(
                            state.loadFailed(
                                message = error.message ?: LOAD_ERROR,
                                unreachable = error.isBridgeUnreachable(),
                                cached = local.toSessions(
                                    previous = state.sessions.orEmpty(),
                                ),
                            ),
                        )
                        return@launch
                    }
                    if (local.isEmpty()) {
                        update(state.loaded(emptyList()))
                        return@launch
                    }
                    update(
                        state.loaded(
                            local.toSessions(
                                serverSessions = sessions,
                                previous = state.sessions.orEmpty(),
                            ),
                        ),
                    )
                    loadInFlight = false
                    loadPreviews(currentLoadGeneration)
                    return@launch
                }
            } finally {
                loadInFlight = false
            }
        }
    }

    // Rows appear after the list request; one aggregate request fills every preview.
    private fun loadPreviews(loadToken: Int) {
        scope.launch {
            val local = listMutex.withLock {
                withContext(ioDispatcher) { storedEntries() }
            }
            if (local.isEmpty() || loadToken != loadGeneration) return@launch
            val previews = withContext(ioDispatcher) {
                runCatching {
                    client.sessionsWithMessages(
                        limit = SESSION_LIMIT,
                        historyLimit = HISTORY_LIMIT,
                    )
                }.getOrNull()
            } ?: return@launch
            val refreshed = listMutex.withLock {
                if (loadToken != loadGeneration) {
                    null
                } else {
                    val current = withContext(ioDispatcher) { storedEntries() }
                    if (loadToken != loadGeneration) {
                        null
                    } else {
                        val next = current.refreshFrom(previews)
                        withContext(ioDispatcher) { persist(next) }
                        next
                    }
                }
            }
            if (refreshed == null || loadToken != loadGeneration) return@launch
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
                listGeneration++
                listMutex.withLock {
                    val current = withContext(ioDispatcher) { storedEntries() }
                    val next = current.withSession(session)
                    withContext(ioDispatcher) { persist(next) }
                }
                update(state.created(session))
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
        val cached = state.find(session.id)
        val merged = if (cached == null) {
            session
        } else {
            session.copy(
                title = session.title.ifBlank { cached.title },
                messages = session.messages.ifEmpty { cached.messages },
                page = session.lavishPageUrl() ?: cached.page,
                pages = session.pages.ifEmpty { cached.pages },
                updated = if (session.updated > 0) session.updated else cached.updated,
                parentId = session.parentId ?: cached.parentId,
                agent = session.agent ?: cached.agent,
                status = session.status.ifBlank { cached.status },
                childrenRunning = if (session.childrenRunning > 0) {
                    session.childrenRunning
                } else {
                    cached.childrenRunning
                },
                childrenCount = if (session.childrenCount > 0) {
                    session.childrenCount
                } else {
                    cached.childrenCount
                },
            )
        }
        listGeneration++
        update(state.withSession(merged))
        onOpen(merged)
        mutateLocalList { it.withSession(merged) }
    }

    /** Add Existing adds the chosen server session to the local list and opens it in one step. */
    fun addExisting(session: Session) {
        open(session)
    }

    /** Removes only the device-local list entry; the server session is never touched. */
    fun removeFromList(sessionId: String) {
        listGeneration++
        update(state.deleted(sessionId))
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            listMutex.withLock {
                val current = withContext(ioDispatcher) { storedEntries() }
                val next = current.withoutSession(sessionId)
                withContext(ioDispatcher) { persist(next) }
            }
            withContext(ioDispatcher) {
                runCatching { cache?.remove(sessionId) }
            }
        }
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
