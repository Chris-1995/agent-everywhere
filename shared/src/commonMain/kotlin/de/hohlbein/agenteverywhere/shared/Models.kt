package de.hohlbein.agenteverywhere.shared

data class Session(
    val id: String,
    val title: String,
    val messages: List<Message> = emptyList(),
    val kind: SessionKind = SessionKind.GENERAL,
    val page: String? = null,
    val updated: Long = 0,
    val pages: List<SessionPage> = emptyList(),
)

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
)

data class Reply(
    val answer: String,
    val user: Message,
    val time: Long = 0,
    val page: String? = null,
)

/** A turn the bridge still runs for a session, outside a local send. */
data class PendingTurn(
    val activity: ToolActivity? = null,
)

/** One older-history page from `GET /sessions/<id>/history?before=<cursor>`. */
data class HistoryPage(
    val messages: List<Message> = emptyList(),
    val next: String? = null,
    val hasMore: Boolean = false,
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
