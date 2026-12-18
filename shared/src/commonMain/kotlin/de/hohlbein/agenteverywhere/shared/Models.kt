package de.hohlbein.agenteverywhere.shared

data class Session(
    val id: String,
    val title: String,
    val messages: List<Message> = emptyList(),
)

data class Message(
    val role: String,
    val text: String,
    val time: Long = 0,
)
