package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.withContext

const val DEFAULT_BRIDGE_URL = "https://opencode-server.tail310833.ts.net:8445"

/** The bridge answered with a non-2xx HTTP response, so it is reachable. */
class BridgeResponseException(val status: Int, message: String) : Exception(message)

fun Throwable.isBridgeUnreachable(): Boolean = this !is BridgeResponseException

interface BridgeClient {
    fun sessions(limit: Int = 20): List<Session>

    fun createSession(
        title: String = "",
        channel: String? = null,
        device: String? = null,
        agent: String = "general",
    ): String

    fun history(sessionId: String, limit: Int = 5): List<Message>

    fun historyHash(sessionId: String): String? = null

    fun historyUpdate(sessionId: String, after: String?, limit: Int = 5): HistoryUpdate? = null

    /** One older page through the bridge `before` cursor; null when unsupported. */
    fun historyPage(sessionId: String, before: String?, limit: Int = 20): HistoryPage? = null

    /** The turn still pending for this session, or null when no turn runs. */
    fun pendingTurn(sessionId: String): PendingTurn? = null

    fun say(sessionId: String, text: String): Reply

    /** Same as [say], reporting growing answer text while the bridge turn is pending. */
    fun say(sessionId: String, text: String, onPartial: (String) -> Unit): Reply =
        say(sessionId, text)

    /** Same as [say], reporting answer text and latest tool activity while pending. */
    fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = say(sessionId, text, onPartial)

    /** Same as [say], also reporting the stored user message once the bridge accepts it. */
    fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply = say(sessionId, text, onPartial, onActivity)

    /** Uploads 16 kHz mono 16-bit PCM and returns the assistant reply. */
    fun sayAudio(sessionId: String, pcm16Mono16k: ByteArray): Reply =
        throw UnsupportedOperationException("audio upload not supported")

    fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = sayAudio(sessionId, pcm16Mono16k)

    /** Same as [sayAudio], also reporting the stored user message once the bridge accepts it. */
    fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply = sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity)

    fun sessionsWithMessages(limit: Int = 20, historyLimit: Int = 5): List<Session> =
        sessions(limit).map { session ->
            session.copy(
                messages = runCatching { history(session.id, historyLimit) }
                    .getOrDefault(emptyList()),
            )
        }

    /**
     * One page of all server sessions, newest first, with a short preview.
     * The default asks for the prefix through [sessionsWithMessages] and drops earlier pages,
     * so older bridge implementations and test clients keep working.
     */
    fun serverSessions(limit: Int, offset: Int = 0, historyLimit: Int = 1): List<Session> =
        sessionsWithMessages(limit = offset + limit, historyLimit = historyLimit)
            .drop(offset)
            .take(limit)

    /** Session detail with tool calls; null when unsupported. */
    fun sessionDetail(sessionId: String): SessionDetail? = null

    /** Shell calls for one session, loaded lazily by the run tree; null when unsupported. */
    fun sessionToolCalls(sessionId: String): List<SessionToolCall>? = null

    /** Parent session with direct children; null when unsupported. */
    fun sessionTree(sessionId: String): SessionTree? = null

    /** Latest Lavish page of the session converted for car templates, or null when absent. */
    fun carPage(sessionId: String, url: String? = null): CarPage? = null

    /**
     * Fetches the page with local car input values and radio selections overlaid
     * before the bridge plans and truncates the delivered rows.
     */
    fun refreshCarPage(
        sessionId: String,
        url: String? = null,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): CarPage? = carPage(sessionId, url)

    /** Sends one car page interaction to the bridge; returns the refreshed page model. */
    fun interactCarPage(
        sessionId: String,
        elementId: String,
        action: String,
        value: String? = null,
        url: String? = null,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): CarPage? = null

    fun card(sessionId: String): DecisionCard?

    fun decision(sessionId: String, questionId: String, optionId: String, end: Boolean): DecisionCard?

    fun deleteSession(sessionId: String): Boolean

    fun setChannel(sessionId: String, channel: String) {}

    fun models(): List<ModelInfo> = emptyList()

    fun sessionModel(sessionId: String): ModelRef? = null

    fun switchModel(sessionId: String, model: ModelRef): ModelRef = model
}

// One send path for the conversation reply and the notification reply.
fun sendReply(
    client: BridgeClient,
    sessionId: String,
    text: String,
    onPartial: (String) -> Unit = {},
    onActivity: (ToolActivity?) -> Unit = {},
    onAccepted: (Message) -> Unit = {},
): Reply = client.say(sessionId, text, onPartial, onActivity, onAccepted)

/** Updates the channel card when a screen opens a session; a failed update stays silent. */
suspend fun BridgeClient.syncChannel(sessionId: String, channel: String) {
    withContext(ioDispatcher) { runCatching { setChannel(sessionId, channel) } }
}
