package de.hohlbein.agenteverywhere.shared

data class Session(
    val id: String,
    val title: String,
    val messages: List<Message> = emptyList(),
    val kind: SessionKind = SessionKind.GENERAL,
    val page: String? = null,
)

data class Message(
    val role: String,
    val text: String,
    val time: Long = 0,
    val agent: String? = null,
    val activity: ToolActivity? = null,
)

data class Reply(
    val answer: String,
    val user: Message,
    val time: Long = 0,
)

/** A turn the bridge still runs for a session, outside a local send. */
data class PendingTurn(
    val activity: ToolActivity? = null,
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
