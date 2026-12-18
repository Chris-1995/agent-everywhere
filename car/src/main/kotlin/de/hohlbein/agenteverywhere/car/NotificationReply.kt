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
