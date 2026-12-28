package de.hohlbein.agenteverywhere.shared

data class Session(
    val id: String,
    val title: String,
    val messages: List<Message> = emptyList(),
    val kind: SessionKind = SessionKind.GENERAL,
    val page: String? = null,
    val updated: Long = 0,
    val pages: List<SessionPage> = emptyList(),
    val parentId: String? = null,
    val agent: String? = null,
    val status: String = "",
    val childrenRunning: Int = 0,
    val childrenCount: Int = 0,
    val channel: String? = null,
)

/** Server-derived list metadata carried by both Session and its local ChatListEntry. */
data class SessionMeta(
    val parentId: String? = null,
    val agent: String? = null,
    val status: String = "",
    val childrenRunning: Int = 0,
    val childrenCount: Int = 0,
)

fun Session.meta(): SessionMeta =
    SessionMeta(parentId, agent, status, childrenRunning, childrenCount)

fun ChatListEntry.meta(): SessionMeta =
    SessionMeta(parentId, agent, status, childrenRunning, childrenCount)

/** Merge a server update into cached metadata; counts always come from the server. */
fun SessionMeta.mergedFrom(server: SessionMeta): SessionMeta = SessionMeta(
    parentId = server.parentId ?: parentId,
    agent = server.agent ?: agent,
    status = server.status.ifBlank { status },
    childrenRunning = server.childrenRunning,
    childrenCount = server.childrenCount,
)

/** Like [mergedFrom], but a zero child count from the server keeps the cached count. */
fun SessionMeta.mergedFromKeepingCounts(server: SessionMeta): SessionMeta = SessionMeta(
    parentId = server.parentId ?: parentId,
    agent = server.agent ?: agent,
    status = server.status.ifBlank { status },
    childrenRunning = if (server.childrenRunning > 0) server.childrenRunning else childrenRunning,
    childrenCount = if (server.childrenCount > 0) server.childrenCount else childrenCount,
)

fun Session.applyMeta(meta: SessionMeta): Session = copy(
    parentId = meta.parentId,
    agent = meta.agent,
    status = meta.status,
    childrenRunning = meta.childrenRunning,
    childrenCount = meta.childrenCount,
)

fun ChatListEntry.applyMeta(meta: SessionMeta): ChatListEntry = copy(
    parentId = meta.parentId,
    agent = meta.agent,
    status = meta.status,
    childrenRunning = meta.childrenRunning,
    childrenCount = meta.childrenCount,
)

/** Whether tapping this session opens the run tree instead of its chat. */
fun Session.hasRunTree(localSessions: List<Session> = emptyList()): Boolean =
    childrenRunning > 0 || childrenCount > 0 ||
        (kind == SessionKind.FACTORY && parentId == null) ||
        localSessions.any { it.parentId == id }

/** One Lavish review page attached to a session (bridge `pages` entry). */
data class SessionPage(
    val url: String,
    val title: String = "",
    val updated: Long = 0,
)

fun Session.lavishPageUrl(): String? =
    page?.trim()?.takeIf { it.isNotEmpty() } ?: pages.lastOrNull()?.url

val Session.lavishPages: List<SessionPage>
    get() = when {
        pages.isNotEmpty() -> pages
        page.isNullOrBlank() -> emptyList()
        else -> listOf(SessionPage(page.trim()))
    }

val Session.hasLavishPage: Boolean
    get() = lavishPages.isNotEmpty()

/** Delivery state of a sent message, shown as one marker on its bubble. */
enum class MessageState { Sending, Queued, Delivered, Failed }

data class Message(
    val role: String,
    val text: String,
    val time: Long = 0,
    val agent: String? = null,
    val activity: ToolActivity? = null,
    val page: String? = null,
    val id: String? = null,
    val state: MessageState? = null,
    val localId: String? = null,
    /** A sent user message carries the prompt response time until history reconciles it. */
    val provisional: Boolean = false,
)

data class Reply(
    val answer: String,
    val user: Message,
    val time: Long = 0,
    val page: String? = null,
    val accepted: Boolean? = null,
    /** The steered prompt's opencode user message id, which is its inbox item id. */
    val inboxId: String? = null,
)

/** A turn the bridge still runs for a session, outside a local send. */
data class PendingTurn(
    val activity: ToolActivity? = null,
)

/** One prompt opencode still holds in a session's inbox, not yet delivered. */
data class PendingMessage(
    val id: String,
    val text: String,
    val delivery: String = "steer",
)

/** One older-history page from `GET /sessions/<id>/history?before=<cursor>`. */
data class HistoryPage(
    val messages: List<Message> = emptyList(),
    val next: String? = null,
    val hasMore: Boolean = false,
)

/** A shell tool call from a session, for the run tree. */
data class SessionToolCall(
    val id: String = "",
    val tool: String = "",
    val command: String = "",
    val status: String = "",
    val output: String = "",
    val time: Long = 0,
)

data class SessionDetail(
    val session: Session,
    val toolCalls: List<SessionToolCall> = emptyList(),
)

/** One run tree: the parent, its direct children and shell calls per session. */
data class SessionTree(
    val session: Session,
    val children: List<Session> = emptyList(),
    val toolCalls: Map<String, List<SessionToolCall>> = emptyMap(),
    val depthLimit: Int = 1,
)


data class ModelInfo(
    val id: String,
    val providerID: String,
    val name: String,
    val variants: List<String> = emptyList(),
    val enabled: Boolean = true,
)

data class ModelRef(
    val id: String,
    val providerID: String,
    val variant: String? = null,
)
