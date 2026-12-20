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
)

data class Reply(
    val answer: String,
    val user: Message,
    val time: Long = 0,
)
