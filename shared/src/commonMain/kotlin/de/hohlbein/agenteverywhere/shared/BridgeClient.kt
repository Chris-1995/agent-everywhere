package de.hohlbein.agenteverywhere.shared

const val DEFAULT_BRIDGE_URL = "https://opencode-server.tail310833.ts.net:8445"

interface BridgeClient {
    fun sessions(limit: Int = 20): List<Session>

    fun history(sessionId: String, limit: Int = 5): List<Message>

    fun say(sessionId: String, text: String): Reply

    fun sessionsWithMessages(limit: Int = 20, historyLimit: Int = 5): List<Session> =
        sessions(limit).map { session ->
            session.copy(
                messages = runCatching { history(session.id, historyLimit) }
                    .getOrDefault(emptyList()),
            )
        }

    fun card(sessionId: String): DecisionCard?

    fun decision(sessionId: String, questionId: String, optionId: String, end: Boolean): DecisionCard?
}

// One send path for the conversation reply and the notification reply.
fun sendReply(client: BridgeClient, sessionId: String, text: String): Reply =
    client.say(sessionId, text)
