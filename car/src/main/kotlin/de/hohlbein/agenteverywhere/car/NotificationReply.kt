package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.Reply

suspend fun handleNotificationReply(
    sessionId: String?,
    text: CharSequence?,
    send: suspend (String, String) -> Reply,
): Reply? {
    val replyText = text?.toString()
    if (sessionId.isNullOrEmpty() || replyText.isNullOrEmpty()) return null
    return send(sessionId, replyText)
}

/** Sends a notification reply and posts the answer, without letting either failure escape. */
suspend fun receiveNotificationReply(
    sessionId: String?,
    text: CharSequence?,
    send: suspend (String, String) -> Reply,
    onReply: suspend (String, Reply) -> Unit = { _, _ -> },
    onFailure: suspend (String, String) -> Unit = { _, _ -> },
): Boolean =
    runCatching {
        handleNotificationReply(sessionId, text, send)?.let { reply ->
            if (reply.answer.isNotBlank()) onReply(sessionId.orEmpty(), reply)
        }
    }.fold(
        onSuccess = { true },
        onFailure = { error ->
            onFailure(text?.toString().orEmpty(), error.message ?: "Could not send the reply")
            false
        },
    )
