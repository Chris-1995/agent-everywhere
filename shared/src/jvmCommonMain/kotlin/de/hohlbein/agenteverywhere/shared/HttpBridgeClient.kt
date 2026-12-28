package de.hohlbein.agenteverywhere.shared

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

private const val TURN_POLL_MS = 1_000L
private const val TURN_POLL_RETRIES = 10
private const val AUDIO_READ_TIMEOUT_MS = 19 * 60 * 1_000

class HttpBridgeClient(
    private val baseUrl: String = DEFAULT_BRIDGE_URL,
) : BridgeClient {
    override fun sessions(limit: Int): List<Session> =
        BridgeProtocolCodec.decodeSessions(
            parseObject(request("GET", "/sessions?limit=$limit")),
        )

    override fun sessionsWithMessages(limit: Int, historyLimit: Int): List<Session> {
        val response = parseObject(request("GET", "/sessions?limit=$limit&history=$historyLimit"))
        val sessions = BridgeProtocolCodec.decodeSessions(response)
        if (BridgeProtocolCodec.hasSessionPreviews(response) || sessions.isEmpty()) return sessions
        // An older bridge ignores `history`; fall back to per-session history calls.
        return sessions.map { session ->
            session.copy(
                messages = runCatching { history(session.id, historyLimit) }
                    .getOrDefault(emptyList()),
            )
        }
    }

    override fun serverSessions(limit: Int, offset: Int, historyLimit: Int): List<Session> =
        sessionsWithMessages(limit = offset + limit, historyLimit = historyLimit)
            .drop(offset)
            .take(limit)

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String {
        val body = BridgeProtocolCodec.encodeCreateSession(title, channel, device, agent).toString()
        val raw = request("POST", "/sessions", body, nullOnNotFound = false)
        val response = parseObject(raw)
        return BridgeProtocolCodec.decodeSessionId(response)
            ?: throw BridgeResponseException(200, "bridge response has no session id")
    }

    override fun history(sessionId: String, limit: Int): List<Message> =
        BridgeProtocolCodec.decodeHistoryMessages(
            parseObject(request("GET", "/sessions/$sessionId/history?limit=$limit")),
        )

    override fun historyHash(sessionId: String): String? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/history/hash") ?: return null
        return BridgeProtocolCodec.decodeHistoryHash(parseObject(raw))
    }

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? {
        // An empty `after` asks a newer bridge for a reset window plus its hash.
        val query = "limit=$limit&after=${after.orEmpty()}"
        val raw = requestOrNull("GET", "/sessions/$sessionId/history?$query") ?: return null
        // An older bridge ignores `after` and returns only the legacy messages object.
        return BridgeProtocolCodec.decodeHistoryUpdateResponse(parseObject(raw))
    }

    override fun historyPage(sessionId: String, before: String?, limit: Int): HistoryPage? {
        val cursor = before?.takeIf { it.isNotBlank() }
            ?.let { URLEncoder.encode(it, "UTF-8") }
            .orEmpty()
        val raw = requestOrNull("GET", "/sessions/$sessionId/history?limit=$limit&before=$cursor")
            ?: return null
        // An older bridge ignores `before` and returns only the legacy messages object.
        return BridgeProtocolCodec.decodeHistoryPageResponse(parseObject(raw))
    }

    override fun sessionDetail(sessionId: String): SessionDetail? {
        val raw = requestOrNull("GET", "/sessions/$sessionId") ?: return null
        return BridgeProtocolCodec.decodeSessionDetail(parseObject(raw), sessionId)
    }

    override fun sessionToolCalls(sessionId: String): List<SessionToolCall>? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/tools") ?: return null
        return BridgeProtocolCodec.decodeToolCallsResponse(parseObject(raw))
    }

    override fun sessionTree(sessionId: String): SessionTree? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/tree") ?: return null
        return BridgeProtocolCodec.decodeSessionTree(parseObject(raw), sessionId)
    }

    override fun pendingTurn(sessionId: String): PendingTurn? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/turn") ?: return null
        return BridgeProtocolCodec.decodePendingTurn(parseObject(raw))
    }

    override fun inbox(sessionId: String): List<PendingMessage> {
        val raw = requestOrNull("GET", "/sessions/$sessionId/inbox") ?: return emptyList()
        val response = parseObject(raw) as JSONObject
        val array = response.optJSONArray("items") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim()
            if (id.isEmpty()) return@mapNotNull null
            PendingMessage(
                id = id,
                text = item.optString("text"),
                delivery = item.optString("delivery").ifBlank { "steer" },
            )
        }
    }

    override fun cancelInbox(sessionId: String, itemId: String): Boolean =
        requestOrNull(
            "DELETE",
            "/sessions/$sessionId/inbox/" + URLEncoder.encode(itemId, "UTF-8"),
        ) != null


    override fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = say(sessionId, text, onPartial, onActivity) {}

    override fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply {
        val body = BridgeProtocolCodec.encodeSay(text).toString()
        // The bridge starts the turn and returns 202 at once when it is still running.
        val response = parseObject(request("POST", "/sessions/$sessionId/say", body))
        val reply = BridgeProtocolCodec.decodeReply(response, text)
        if (!BridgeProtocolCodec.isPending(response)) {
            onAccepted(reply.user)
            return reply
        }
        onAccepted(reply.user)
        return finishTurn(sessionId, response, text, onPartial, onActivity)
    }



    override fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = sayAudio(sessionId, pcm16Mono16k, onPartial, onActivity) {}

    override fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
        onAccepted: (Message) -> Unit,
    ): Reply {
        val response = parseObject(
            requestBytes(
                "POST",
                "/sessions/$sessionId/audio",
                pcm16Mono16k,
                "audio/l16;rate=16000;channels=1",
                AUDIO_READ_TIMEOUT_MS,
            ),
        )
        val reply = BridgeProtocolCodec.decodeReply(response, "")
        if (!BridgeProtocolCodec.isPending(response)) {
            onAccepted(reply.user)
            return reply
        }
        onAccepted(reply.user)
        return finishTurn(sessionId, response, "", onPartial, onActivity)
    }

    /** Same turn-polling contract as /say: 202 pending means poll /turn. */
    private fun finishTurn(
        sessionId: String,
        response: Any,
        fallbackText: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply {
        val responseObj = response as JSONObject
        // A steered prompt shares the running turn's final answer but must keep its own
        // user text, not the turn's first prompt, and its inbox item id.
        val sentUser = responseObj.optJSONObject("user")
        val sentInboxId = if (responseObj.isNull("user_id")) {
            null
        } else {
            responseObj.optString("user_id").ifBlank { null }
        }
        if (!BridgeProtocolCodec.isPending(response)) {
            return BridgeProtocolCodec.decodeReply(response, fallbackText, sentUser, sentInboxId)
        }
        val turn = BridgeProtocolCodec.decodeTurnId(response)
        val path = if (turn.isEmpty()) {
            "/sessions/$sessionId/turn"
        } else {
            "/sessions/$sessionId/turn?turn=$turn"
        }
        var shown = ""
        var shownActivity: ToolActivity? = null
        fun update(raw: Any) {
            val partial = BridgeProtocolCodec.decodePartialText(raw)
            if (partial != shown) {
                shown = partial
                onPartial(partial)
            }
            val activity = BridgeProtocolCodec.decodeActivityField(raw)
            if (activity != null && activity != shownActivity) {
                shownActivity = activity
                onActivity(activity)
            }
        }
        update(response)
        while (true) {
            Thread.sleep(TURN_POLL_MS)
            val polled = parseObject(pollTurn(path) {
                // A dropped connection must not leave a stale preview or activity on screen.
                if (shown.isNotEmpty()) {
                    shown = ""
                    onPartial("")
                }
                if (shownActivity != null) {
                    shownActivity = null
                    onActivity(null)
                }
            })
            if (!BridgeProtocolCodec.isPending(polled)) {
                return BridgeProtocolCodec.decodeReply(polled, fallbackText, sentUser, sentInboxId)
            }
            update(polled)
        }
    }

    // A brief tailnet drop or bridge restart must resume the same turn, not fail the send.
    private fun pollTurn(path: String, onConnectionLost: () -> Unit): String {
        var retries = 0
        while (true) {
            try {
                return request("GET", path)
            } catch (e: IOException) {
                if (retries >= TURN_POLL_RETRIES) throw e
                onConnectionLost()
                retries++
                Thread.sleep(TURN_POLL_MS)
            }
        }
    }

    override fun carPage(sessionId: String, url: String?): CarPage? {
        val query = url?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "?url=" + URLEncoder.encode(it, "UTF-8") }
            .orEmpty()
        return requestOrNull("GET", "/sessions/$sessionId/car-page$query")
            ?.let { BridgeProtocolCodec.decodeCarPage(parseObject(it)) }
    }

    override fun refreshCarPage(
        sessionId: String,
        url: String?,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ): CarPage? {
        val body = BridgeProtocolCodec.encodeCarPageRefresh(url, inputs, radios).toString()
        return requestOrNull("POST", "/sessions/$sessionId/car-page", body)
            ?.let { BridgeProtocolCodec.decodeCarPage(parseObject(it)) }
    }

    override fun interactCarPage(
        sessionId: String,
        elementId: String,
        action: String,
        value: String?,
        url: String?,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ): CarPage? {
        val body = BridgeProtocolCodec.encodeCarPageInteraction(
            elementId,
            action,
            value,
            url,
            inputs,
            radios,
        ).toString()
        return requestOrNull("POST", "/sessions/$sessionId/page/interaction", body)
            ?.let { BridgeProtocolCodec.decodeCarPage(parseObject(it)) }
    }

    override fun card(sessionId: String): DecisionCard? =
        requestOrNull("GET", "/sessions/$sessionId/card")
            ?.let { BridgeProtocolCodec.decodeDecisionCard(parseObject(it)) }

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? {
        val body = BridgeProtocolCodec.encodeDecision(questionId, optionId, end).toString()
        return requestOrNull("POST", "/sessions/$sessionId/decision", body)
            ?.let { BridgeProtocolCodec.decodeDecisionCard(parseObject(it)) }
    }

    override fun deleteSession(sessionId: String): Boolean =
        requestOrNull("DELETE", "/sessions/$sessionId") != null

    override fun setChannel(sessionId: String, channel: String) {
        val body = BridgeProtocolCodec.encodeChannel(channel).toString()
        request("POST", "/sessions/$sessionId/channel", body)
    }

    override fun models(): List<ModelInfo> =
        BridgeProtocolCodec.decodeModels(parseObject(request("GET", "/models")))

    override fun sessionModel(sessionId: String): ModelRef? =
        requestOrNull("GET", "/sessions/$sessionId/model")
            ?.let { BridgeProtocolCodec.decodeModelRef(parseObject(it)) }

    override fun switchModel(sessionId: String, model: ModelRef): ModelRef {
        val body = BridgeProtocolCodec.encodeSwitchModel(model).toString()
        val response = parseObject(request("POST", "/sessions/$sessionId/model", body))
        return BridgeProtocolCodec.decodeModelRef(response)
            ?: throw BridgeResponseException(200, "bridge response has no model")
    }

    private fun parseObject(raw: String): Any = try {
        BridgeProtocolCodec.parseObject(raw)
    } catch (e: Exception) {
        // Android's JSONException extends Exception, not RuntimeException.
        throw BridgeResponseException(200, "bridge returned invalid JSON")
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        readTimeoutMs: Int = 30_000,
        nullOnNotFound: Boolean = true,
    ): String = requestOrNull(method, path, body, readTimeoutMs, nullOnNotFound)
        ?: throw BridgeResponseException(404, "bridge returned HTTP 404")

    private fun requestOrNull(
        method: String,
        path: String,
        body: String? = null,
        readTimeoutMs: Int = 30_000,
        nullOnNotFound: Boolean = true,
    ): String? {
        val connection = URL(baseUrl.trimEnd('/') + path)
            .openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = readTimeoutMs
        return try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body) }
            }
            val status = connection.responseCode
            when {
                status == 404 && nullOnNotFound -> null
                status !in 200..299 -> {
                    val errorBody = runCatching {
                        connection.errorStream?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                    throw BridgeResponseException(status, errorMessage(errorBody, status))
                }
                else -> connection.inputStream.bufferedReader().use { it.readText() }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun requestBytes(
        method: String,
        path: String,
        body: ByteArray,
        contentType: String,
        readTimeoutMs: Int = 30_000,
    ): String {
        val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = readTimeoutMs
        return try {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", contentType)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            when {
                status !in 200..299 -> {
                    val errorBody = runCatching {
                        connection.errorStream?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                    throw BridgeResponseException(status, errorMessage(errorBody, status))
                }
                else -> connection.inputStream.bufferedReader().use { it.readText() }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun errorMessage(body: String?, status: Int): String {
        val error = BridgeProtocolCodec.decodeError(body)
        return if (error.isNullOrEmpty()) "bridge returned HTTP $status" else error
    }
}
