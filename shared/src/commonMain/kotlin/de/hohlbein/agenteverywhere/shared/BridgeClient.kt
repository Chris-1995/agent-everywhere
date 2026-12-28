package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.withContext

const val DEFAULT_BRIDGE_URL = "https://opencode-server.tail310833.ts.net:8445"

/** The bridge answered with a non-2xx HTTP response, so it is reachable. */
class BridgeResponseException(val status: Int, message: String) : Exception(message)

fun Throwable.isBridgeUnreachable(): Boolean = this !is BridgeResponseException

interface ServerSessionsApi {
    /** One page of all server sessions, newest first, with a short preview. */
    fun serverSessions(limit: Int, offset: Int = 0, historyLimit: Int = 1): List<Session>
}

interface SessionCreateApi {
    fun createSession(
        title: String = "",
        channel: String? = null,
        device: String? = null,
        agent: String = "general",
    ): String
}

interface SessionListApi : SessionCreateApi {
    fun sessions(limit: Int = 20): List<Session>

    fun sessionsWithMessages(limit: Int = 20, historyLimit: Int = 5): List<Session>
}

interface SessionDeleteApi {
    fun deleteSession(sessionId: String): Boolean
}

interface SayApi {
    /** Same as the simple send, reporting growing answer text and latest tool activity. */
    fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply

    /** Same as [say], also reporting the stored user message once the bridge accepts it. */
    fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply = say(sessionId, text, onPartial, onActivity)
}

fun SayApi.say(sessionId: String, text: String): Reply =
    say(sessionId, text, {}, {})

/** Same as [say], reporting growing answer text while the bridge turn is pending. */
fun SayApi.say(sessionId: String, text: String, onPartial: (String) -> Unit): Reply =
    say(sessionId, text, onPartial, {})

interface AudioSayApi {
    /** Uploads 16 kHz mono 16-bit PCM and returns the assistant reply. */
    fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply

    /** Same as [sayAudio], also reporting the stored user message once the bridge accepts it. */
    fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply = sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity)
}

fun AudioSayApi.sayAudio(sessionId: String, pcm16Mono16k: ByteArray): Reply =
    sayAudio(sessionId, pcm16Mono16k, {}, {})

interface ChatHistoryApi {
    fun history(sessionId: String, limit: Int = 5): List<Message>

    fun historyHash(sessionId: String): String?

    fun historyUpdate(sessionId: String, after: String?, limit: Int = 5): HistoryUpdate?

    /** One older page through the bridge `before` cursor; null when unsupported. */
    fun historyPage(sessionId: String, before: String?, limit: Int = 20): HistoryPage?

    /** The turn still pending for this session, or null when no turn runs. */
    fun pendingTurn(sessionId: String): PendingTurn?

    /** Prompts opencode still holds in the session inbox, oldest first. */
    fun inbox(sessionId: String): List<PendingMessage> = emptyList()

    /** Cancels one undelivered inbox prompt; true when it is gone. */
    fun cancelInbox(sessionId: String, itemId: String): Boolean = false
}

interface ChatApi : ChatHistoryApi, SayApi, AudioSayApi

interface DecisionApi {
    fun card(sessionId: String): DecisionCard?

    fun decision(sessionId: String, questionId: String, optionId: String, end: Boolean): DecisionCard?
}

interface CarPageApi {
    /** Latest Lavish page of the session converted for car templates, or null when absent. */
    fun carPage(sessionId: String, url: String? = null): CarPage?

    /**
     * Fetches the page with local car input values and radio selections overlaid
     * before the bridge plans and truncates the delivered rows.
     */
    fun refreshCarPage(
        sessionId: String,
        url: String? = null,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): CarPage?

    /** Sends one car page interaction to the bridge; returns the refreshed page model. */
    fun interactCarPage(
        sessionId: String,
        elementId: String,
        action: String,
        value: String? = null,
        url: String? = null,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): CarPage?
}

interface SessionTreeApi {
    /** Session detail with tool calls; null when unsupported. */
    fun sessionDetail(sessionId: String): SessionDetail?

    /** Shell calls for one session, loaded lazily by the run tree; null when unsupported. */
    fun sessionToolCalls(sessionId: String): List<SessionToolCall>?

    /** Parent session with direct children; null when unsupported. */
    fun sessionTree(sessionId: String): SessionTree?
}

interface PageApi : DecisionApi, CarPageApi, SessionTreeApi

interface ModelApi {
    fun models(): List<ModelInfo>

    fun sessionModel(sessionId: String): ModelRef?

    fun switchModel(sessionId: String, model: ModelRef): ModelRef
}

interface ChannelApi {
    fun setChannel(sessionId: String, channel: String)
}

/** All bridge roles together for screens that share one HTTP client. */
interface BridgeClient :
    SessionListApi,
    ServerSessionsApi,
    SessionDeleteApi,
    ChatApi,
    PageApi,
    ModelApi,
    ChannelApi

// One send path for the conversation reply and the notification reply.
fun sendReply(
    client: SayApi,
    sessionId: String,
    text: String,
    onPartial: (String) -> Unit = {},
    onActivity: (ToolActivity?) -> Unit = {},
    onAccepted: (Message) -> Unit = {},
): Reply = client.say(sessionId, text, onPartial, onActivity, onAccepted)

/** Updates the channel card when a screen opens a session; a failed update stays silent. */
suspend fun ChannelApi.syncChannel(sessionId: String, channel: String) {
    withContext(ioDispatcher) { runCatching { setChannel(sessionId, channel) } }
}
