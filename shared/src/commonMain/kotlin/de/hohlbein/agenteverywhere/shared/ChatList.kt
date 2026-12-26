package de.hohlbein.agenteverywhere.shared

/**
 * One device-local chat list entry: the session id plus cached list metadata.
 * The server session stays the source of truth for the conversation.
 */
data class ChatListEntry(
    val sessionId: String,
    val title: String = "",
    val preview: String = "",
    val time: Long = 0,
    val kind: SessionKind = SessionKind.GENERAL,
    val page: String? = null,
    val pages: List<SessionPage> = emptyList(),
    val parentId: String? = null,
    val agent: String? = null,
    val status: String = "",
    val childrenRunning: Int = 0,
    val childrenCount: Int = 0,
)

interface ChatListStore {
    fun load(): List<ChatListEntry>

    fun save(entries: List<ChatListEntry>)
}

class InMemoryChatListStore(initial: List<ChatListEntry> = emptyList()) : ChatListStore {
    private var entries: List<ChatListEntry> = initial

    override fun load(): List<ChatListEntry> = entries

    override fun save(entries: List<ChatListEntry>) {
        this.entries = entries
    }
}

fun Session.toChatListEntry(): ChatListEntry {
    val latest = messages.lastOrNull { it.text.isNotBlank() }
    return ChatListEntry(
        sessionId = id,
        title = title,
        preview = latest?.text.orEmpty(),
        time = latest?.time ?: 0L,
        kind = kind,
        page = lavishPageUrl(),
        pages = pages,
        parentId = parentId,
        agent = agent,
        status = status,
        childrenRunning = childrenRunning,
        childrenCount = childrenCount,
    )
}

fun ChatListEntry.toSession(): Session = Session(
    id = sessionId,
    title = title,
    messages = if (preview.isNotBlank()) {
        listOf(Message("assistant", preview, time))
    } else {
        emptyList()
    },
    kind = kind,
    page = page,
    pages = pages,
    parentId = parentId,
    agent = agent,
    status = status,
    childrenRunning = childrenRunning,
    childrenCount = childrenCount,
)

fun ChatListEntry.updatedFrom(session: Session): ChatListEntry {
    val latest = session.messages.lastOrNull { it.text.isNotBlank() }
    return copy(
        title = session.title.ifBlank { title },
        kind = session.kind,
        page = session.lavishPageUrl() ?: page,
        pages = session.pages.ifEmpty { pages },
        preview = latest?.text ?: preview,
        time = latest?.time ?: time,
        parentId = session.parentId ?: parentId,
        agent = session.agent ?: agent,
        status = session.status.ifBlank { status },
        childrenRunning = session.childrenRunning,
        childrenCount = session.childrenCount,
    )
}

fun List<ChatListEntry>.withSession(session: Session): List<ChatListEntry> =
    if (any { it.sessionId == session.id }) {
        map { entry ->
            if (entry.sessionId == session.id) entry.updatedFrom(session) else entry
        }
    } else {
        this + session.toChatListEntry()
    }

private fun Session.updatedFrom(session: Session): Session = copy(
    title = session.title.ifBlank { title },
    kind = session.kind,
    page = session.lavishPageUrl() ?: page,
    pages = session.pages.ifEmpty { pages },
    updated = if (session.updated > 0) session.updated else updated,
    messages = session.messages.ifEmpty { messages },
    parentId = session.parentId ?: parentId,
    agent = session.agent ?: agent,
    status = session.status.ifBlank { status },
    childrenRunning = session.childrenRunning,
    childrenCount = session.childrenCount,
)

fun List<Session>.updatedWithSession(session: Session): List<Session> =
    if (any { it.id == session.id }) {
        map { existing ->
            if (existing.id == session.id) existing.updatedFrom(session) else existing
        }
    } else {
        this + session
    }

fun List<ChatListEntry>.withoutSession(sessionId: String): List<ChatListEntry> =
    filterNot { it.sessionId == sessionId }

fun List<ChatListEntry>.refreshFrom(sessions: List<Session>): List<ChatListEntry> {
    val byId = sessions.associateBy { it.id }
    return map { entry -> byId[entry.sessionId]?.let { entry.updatedFrom(it) } ?: entry }
}

/** Local list sessions with the newest server metadata and the last known preview. */
fun List<ChatListEntry>.toSessions(
    serverSessions: List<Session> = emptyList(),
    previous: List<Session> = emptyList(),
): List<Session> {
    val serverById = serverSessions.associateBy { it.id }
    val previousById = previous.associateBy { it.id }
    return refreshFrom(serverSessions).map { entry ->
        val cached = entry.toSession()
        val server = serverById[entry.sessionId]
        val prior = previousById[entry.sessionId]
        val messages = when {
            server != null && server.messages.isNotEmpty() -> server.messages
            prior != null && prior.messages.isNotEmpty() -> prior.messages
            else -> cached.messages
        }
        cached.copy(
            messages = messages,
            updated = if (server != null && server.updated > 0) server.updated else cached.updated,
            pages = server?.pages?.ifEmpty { cached.pages } ?: cached.pages,
            parentId = server?.parentId ?: cached.parentId,
            agent = server?.agent ?: cached.agent,
            status = server?.status?.ifBlank { cached.status } ?: cached.status,
            childrenRunning = server?.childrenRunning ?: cached.childrenRunning,
            childrenCount = server?.childrenCount ?: cached.childrenCount,
        )
    }
}
