package de.hohlbein.agenteverywhere.shared

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val TURN_POLL_MS = 1_000L
private const val TURN_POLL_RETRIES = 10
// The bridge transcribes up to 16 MiB before responding: 9 chunks * 120 s plus the turn.
private const val AUDIO_READ_TIMEOUT_MS = 19 * 60 * 1_000

class HttpBridgeClient(
    private val baseUrl: String = DEFAULT_BRIDGE_URL,
) : BridgeClient {
    override fun sessions(limit: Int): List<Session> =
        parseSessions(
            parseObject(request("GET", "/sessions?limit=$limit"))
                .optJSONArray("sessions") ?: JSONArray(),
        )

    override fun sessionsWithMessages(limit: Int, historyLimit: Int): List<Session> {
        val array = parseObject(request("GET", "/sessions?limit=$limit&history=$historyLimit"))
            .optJSONArray("sessions") ?: JSONArray()
        val hasPreviews = (0 until array.length()).any { index ->
            array.optJSONObject(index)?.has("messages") == true
        }
        val sessions = parseSessions(array)
        if (hasPreviews || sessions.isEmpty()) return sessions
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

    private fun parseSessions(array: JSONArray): List<Session> =
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            if (item.optString("id").isEmpty()) null else parseSession(item, "")
        }

    private fun parseSession(item: JSONObject, fallbackId: String): Session {
        val pages = parseSessionPages(item.optJSONArray("pages"))
        return Session(
            id = optionalString(item, "id") ?: fallbackId,
            title = item.optString("title", ""),
            messages = parseMessages(item.optJSONArray("messages")),
            kind = SessionKind.fromWire(optionalString(item, "kind")),
            page = optionalString(item, "page") ?: pages.lastOrNull()?.url,
            updated = item.optLong("updated", 0L),
            pages = pages,
        ).applyMeta(
            SessionMeta(
                parentId = optionalString(item, "parent_id"),
                agent = optionalString(item, "agent"),
                status = item.optString("status", ""),
                childrenRunning = item.optInt("children_running", 0),
                childrenCount = item.optInt("children_count", 0),
            ),
        )
    }

    private fun parseToolCalls(array: JSONArray?): List<SessionToolCall> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                SessionToolCall(
                    id = item.optString("id", ""),
                    tool = item.optString("tool", ""),
                    command = item.optString("command", ""),
                    status = item.optString("status", ""),
                    output = item.optString("output", ""),
                    time = item.optLong("time", 0L),
                )
            }
        }

    private fun parseSessionPages(array: JSONArray?): List<SessionPage> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val url = optionalString(item, "url")
                if (url.isNullOrBlank()) {
                    null
                } else {
                    SessionPage(
                        url = url,
                        title = optionalString(item, "title") ?: "",
                        updated = item.optLong("updated", 0L),
                    )
                }
            }
        }

    private fun parseMessages(array: JSONArray?): List<Message> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                Message(
                    role = item.optString("role"),
                    text = item.optString("text"),
                    time = item.optLong("time", 0L),
                    agent = optionalString(item, "agent"),
                    activity = parseToolActivity(item.optJSONObject("activity")),
                    page = optionalString(item, "page"),
                )
            }
        }

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String {
        val body = JSONObject()
            .put("title", title)
            .put("agent", agent)
        if (channel != null) body.put("channel", channel)
        if (device != null) body.put("device", device)
        val raw = request("POST", "/sessions", body.toString(), nullOnNotFound = false)
        val response = parseObject(raw)
        return optionalString(response, "id")
            ?: throw BridgeResponseException(200, "bridge response has no session id")
    }

    override fun history(sessionId: String, limit: Int): List<Message> {
        val array = parseObject(request("GET", "/sessions/$sessionId/history?limit=$limit"))
            .optJSONArray("messages") ?: JSONArray()
        return parseMessages(array)
    }

    override fun historyHash(sessionId: String): String? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/history/hash") ?: return null
        return optionalString(parseObject(raw), "hash")
    }

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? {
        // An empty `after` asks a newer bridge for a reset window plus its hash.
        val query = "limit=$limit&after=${after.orEmpty()}"
        val raw = requestOrNull("GET", "/sessions/$sessionId/history?$query") ?: return null
        val obj = parseObject(raw)
        // An older bridge ignores `after` and returns only the legacy messages object.
        if (!obj.has("changed")) return null
        return HistoryUpdate(
            changed = obj.optBoolean("changed", true),
            hash = optionalString(obj, "hash"),
            messages = parseMessages(obj.optJSONArray("messages")),
            reset = obj.optBoolean("reset", false),
        )
    }

    override fun historyPage(sessionId: String, before: String?, limit: Int): HistoryPage? {
        val cursor = before?.takeIf { it.isNotBlank() }
            ?.let { URLEncoder.encode(it, "UTF-8") }
            .orEmpty()
        val raw = requestOrNull("GET", "/sessions/$sessionId/history?limit=$limit&before=$cursor")
            ?: return null
        val obj = parseObject(raw)
        // An older bridge ignores `before` and returns only the legacy messages object.
        if (!obj.has("next") || !obj.has("has_more")) return null
        val next = optionalString(obj, "next")
        return HistoryPage(
            messages = parseMessages(obj.optJSONArray("messages")),
            next = next,
            hasMore = next != null && obj.optBoolean("has_more", false),
        )
    }

    override fun sessionDetail(sessionId: String): SessionDetail? {
        val raw = requestOrNull("GET", "/sessions/$sessionId") ?: return null
        val obj = parseObject(raw)
        return SessionDetail(
            session = parseSession(obj, sessionId),
            toolCalls = parseToolCalls(obj.optJSONArray("tool_calls")),
        )
    }

    override fun sessionToolCalls(sessionId: String): List<SessionToolCall>? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/tools") ?: return null
        return parseToolCalls(parseObject(raw).optJSONArray("tool_calls"))
    }

    override fun sessionTree(sessionId: String): SessionTree? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/tree") ?: return null
        val obj = parseObject(raw)
        val session = obj.optJSONObject("session")?.let { parseSession(it, sessionId) }
            ?: return null
        val childrenArray = obj.optJSONArray("children") ?: JSONArray()
        val children = (0 until childrenArray.length()).mapNotNull { index ->
            childrenArray.optJSONObject(index)?.let { parseSession(it, "") }
        }
        val callsObj = obj.optJSONObject("tool_calls") ?: JSONObject()
        val toolCalls = callsObj.keys().asSequence().associateWith { key ->
            parseToolCalls(callsObj.optJSONArray(key))
        }
        return SessionTree(
            session = session,
            children = children,
            toolCalls = toolCalls,
            depthLimit = obj.optInt("depth_limit", 1),
        )
    }

    override fun pendingTurn(sessionId: String): PendingTurn? {
        val raw = requestOrNull("GET", "/sessions/$sessionId/turn") ?: return null
        val response = parseObject(raw)
        if (!response.optBoolean("pending", false)) return null
        return PendingTurn(parseToolActivity(response.optJSONObject("activity")))
    }

    override fun inbox(sessionId: String): List<PendingMessage> {
        val raw = requestOrNull("GET", "/sessions/$sessionId/inbox") ?: return emptyList()
        val array = parseObject(raw).optJSONArray("items") ?: return emptyList()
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
    ): Reply {
        val body = JSONObject().put("text", text).toString()
        // The bridge starts the turn and returns 202 at once when it is still running.
        val response = parseObject(request("POST", "/sessions/$sessionId/say", body))
        return finishTurn(sessionId, response, text, onPartial, onActivity)
    }



    override fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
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
        return finishTurn(sessionId, response, "", onPartial, onActivity)
    }

    /** Same turn-polling contract as /say: 202 pending means poll /turn. */
    private fun finishTurn(
        sessionId: String,
        response: JSONObject,
        fallbackText: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply {
        // A steered prompt shares the running turn's final answer but must keep its own
        // user text, not the turn's first prompt, and its inbox item id.
        val sentUser = response.optJSONObject("user")
        val sentInboxId = optionalString(response, "user_id")
        if (!response.optBoolean("pending", false)) {
            return parseReply(response, fallbackText, sentUser, sentInboxId)
        }
        val turn = response.optString("turn")
        val path = if (turn.isEmpty()) {
            "/sessions/$sessionId/turn"
        } else {
            "/sessions/$sessionId/turn?turn=$turn"
        }
        var shown = ""
        var shownActivity: ToolActivity? = null
        fun update(raw: JSONObject) {
            val partial = raw.optString("partial")
            if (partial != shown) {
                shown = partial
                onPartial(partial)
            }
            val activity = parseToolActivity(raw.optJSONObject("activity"))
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
            if (!polled.optBoolean("pending", false)) {
                return parseReply(polled, fallbackText, sentUser, sentInboxId)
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

    private fun parseReply(
        response: JSONObject,
        fallbackText: String,
        preferredUser: JSONObject? = null,
        inboxId: String? = null,
    ): Reply {
        val user = preferredUser ?: response.optJSONObject("user") ?: JSONObject()
        return Reply(
            answer = response.optString("answer"),
            user = Message(
                role = "user",
                text = user.optString("text", fallbackText),
                time = user.optLong("time", 0L),
                page = optionalString(user, "page"),
            ),
            time = response.optLong("time", 0L),
            page = optionalString(response, "page"),
            inboxId = inboxId,
        )
    }

    override fun carPage(sessionId: String, url: String?): CarPage? {
        val query = url?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "?url=" + URLEncoder.encode(it, "UTF-8") }
            .orEmpty()
        return requestOrNull("GET", "/sessions/$sessionId/car-page$query")
            ?.let(::parseCarPage)
    }

    override fun refreshCarPage(
        sessionId: String,
        url: String?,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ): CarPage? {
        val body = JSONObject()
        if (!url.isNullOrBlank()) body.put("url", url.trim())
        putCarPageForm(body, inputs, radios)
        return requestOrNull("POST", "/sessions/$sessionId/car-page", body.toString())
            ?.let(::parseCarPage)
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
        val body = JSONObject()
            .put("element", elementId)
            .put("action", action)
        if (value != null) body.put("value", value)
        if (!url.isNullOrBlank()) body.put("url", url.trim())
        putCarPageForm(body, inputs, radios)
        return requestOrNull("POST", "/sessions/$sessionId/page/interaction", body.toString())
            ?.let(::parseCarPage)
    }

    private fun putCarPageForm(
        body: JSONObject,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ) {
        if (inputs.isNotEmpty()) {
            val json = JSONObject()
            inputs.forEach { (id, value) -> json.put(id, value) }
            body.put("inputs", json)
        }
        if (radios.isNotEmpty()) {
            val json = JSONObject()
            radios.forEach { (id, value) -> json.put(id, value) }
            body.put("radios", json)
        }
    }

    private fun parseCarPage(raw: String): CarPage {
        val obj = parseObject(raw)
        val blocksJson = obj.optJSONArray("blocks") ?: JSONArray()
        val blocks = (0 until blocksJson.length()).mapNotNull { index ->
            val item = blocksJson.optJSONObject(index) ?: return@mapNotNull null
            when (item.optString("type")) {
                "text" -> CarPageBlock.Text(
                    id = item.optString("id"),
                    text = item.optString("text"),
                    heading = item.optInt("heading", 0),
                )
                "rows" -> CarPageBlock.Rows(
                    id = item.optString("id"),
                    label = item.optString("label"),
                    items = parseCarPageRows(item.optJSONArray("items")),
                )
                "radio" -> CarPageBlock.Radio(
                    id = item.optString("id"),
                    label = item.optString("label"),
                    options = parseCarPageOptions(item.optJSONArray("options")),
                )
                "buttons" -> CarPageBlock.Buttons(
                    id = item.optString("id"),
                    items = parseCarPageButtons(item.optJSONArray("items")),
                )
                "input" -> CarPageBlock.Input(
                    id = item.optString("id"),
                    label = item.optString("label"),
                    value = item.optString("value"),
                    placeholder = item.optString("placeholder"),
                    multiline = item.optBoolean("multiline", false),
                )
                "image" -> CarPageBlock.Image(
                    id = item.optString("id"),
                    url = item.optString("url"),
                    alt = item.optString("alt"),
                )
                else -> null
            }
        }
        return CarPage(
            url = itemString(obj, "url"),
            title = itemString(obj, "title"),
            blocks = blocks,
            fallback = itemString(obj, "fallback"),
            phoneHint = itemString(obj, "phone_hint").ifBlank { CAR_PAGE_PHONE_HINT },
            rows = parseCarPageRows(obj.optJSONArray("rows")),
        )
    }

    private fun parseCarPageRows(array: JSONArray?): List<CarPageRow> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                CarPageRow(
                    id = item.optString("id"),
                    title = item.optString("title"),
                    text = item.optString("text"),
                    action = item.optString("action"),
                    element = item.optString("element"),
                    option = item.optString("option"),
                    enabled = item.optBoolean("enabled", true),
                    imageUrl = item.optString("image"),
                    mic = item.optBoolean("mic", false),
                )
            }
        }

    private fun parseCarPageOptions(array: JSONArray?): List<CarPageOption> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                if (id.isBlank()) return@mapNotNull null
                CarPageOption(
                    id = id,
                    label = item.optString("label"),
                    text = item.optString("text"),
                    selected = item.optBoolean("selected", false),
                )
            }
        }

    private fun parseCarPageButtons(array: JSONArray?): List<CarPageButton> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                if (id.isBlank()) return@mapNotNull null
                CarPageButton(
                    id = id,
                    label = item.optString("label"),
                    enabled = item.optBoolean("enabled", true),
                )
            }
        }

    private fun itemString(obj: JSONObject, key: String): String =
        if (obj.isNull(key)) "" else obj.optString(key)

    override fun card(sessionId: String): DecisionCard? =
        requestOrNull("GET", "/sessions/$sessionId/card")?.let(::parseCard)

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? {
        val body = JSONObject()
            .put("question", questionId)
            .put("option", optionId)
            .put("end", end)
            .toString()
        return requestOrNull("POST", "/sessions/$sessionId/decision", body)?.let(::parseCard)
    }

    override fun deleteSession(sessionId: String): Boolean =
        requestOrNull("DELETE", "/sessions/$sessionId") != null

    override fun setChannel(sessionId: String, channel: String) {
        val body = JSONObject().put("channel", channel).toString()
        request("POST", "/sessions/$sessionId/channel", body)
    }

    override fun models(): List<ModelInfo> {
        val array = parseObject(request("GET", "/models")).optJSONArray("models") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim()
            val provider = item.optString("providerID").trim()
            if (id.isEmpty() || provider.isEmpty()) return@mapNotNull null
            val variantsJson = item.optJSONArray("variants")
            val variants = buildList {
                if (variantsJson != null) {
                    for (variantIndex in 0 until variantsJson.length()) {
                        val variant = variantsJson.optString(variantIndex).trim()
                        if (variant.isNotEmpty() && variant !in this) add(variant)
                    }
                }
            }
            ModelInfo(
                id = id,
                providerID = provider,
                name = item.optString("name").trim().ifEmpty { id },
                variants = variants,
                enabled = item.optBoolean("enabled", true),
            )
        }
    }

    override fun sessionModel(sessionId: String): ModelRef? =
        requestOrNull("GET", "/sessions/$sessionId/model")?.let { parseModelRef(parseObject(it)) }

    override fun switchModel(sessionId: String, model: ModelRef): ModelRef {
        val ref = JSONObject()
            .put("id", model.id)
            .put("providerID", model.providerID)
        val variant = model.variant?.trim().orEmpty()
        if (variant.isNotEmpty() && variant != "default") ref.put("variant", variant)
        val body = JSONObject().put("model", ref).toString()
        val response = parseObject(request("POST", "/sessions/$sessionId/model", body))
        return parseModelRef(response)
            ?: throw BridgeResponseException(200, "bridge response has no model")
    }

    private fun parseModelRef(obj: JSONObject): ModelRef? {
        val id = obj.optString("id").trim()
        val provider = obj.optString("providerID").trim()
        if (id.isEmpty() || provider.isEmpty()) return null
        return ModelRef(
            id = id,
            providerID = provider,
            variant = optionalString(obj, "variant"),
        )
    }

    private fun parseCard(raw: String): DecisionCard {
        val obj = parseObject(raw)
        val questionsJson = obj.optJSONArray("questions") ?: JSONArray()
        val questions = (0 until questionsJson.length()).mapNotNull { index ->
            val item = questionsJson.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            val optionsJson = item.optJSONArray("options") ?: JSONArray()
            val options = (0 until optionsJson.length()).mapNotNull { optionIndex ->
                val option = optionsJson.optJSONObject(optionIndex) ?: return@mapNotNull null
                val optionId = option.optString("id")
                if (optionId.isEmpty()) return@mapNotNull null
                DecisionOption(
                    id = optionId,
                    label = option.optString("label"),
                    hint = optionalString(option, "hint"),
                )
            }
            DecisionQuestion(
                id = id,
                label = item.optString("label"),
                options = options,
                recommended = optionalString(item, "recommended"),
            )
        }
        val answersJson = obj.optJSONObject("answers")
        val answers = buildMap {
            if (answersJson != null) {
                for (key in answersJson.keys()) put(key, answersJson.optString(key))
            }
        }
        return DecisionCard(
            title = obj.optString("title"),
            subtitle = obj.optString("subtitle"),
            questions = questions,
            answers = answers,
            closed = obj.optBoolean("closed", false),
        )
    }

    private fun parseObject(raw: String): JSONObject = try {
        JSONObject(raw)
    } catch (e: JSONException) {
        throw BridgeResponseException(200, "bridge returned invalid JSON")
    }

    private fun optionalString(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).ifBlank { null }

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
        val error = runCatching { JSONObject(body.orEmpty()).optString("error") }.getOrNull()
        return if (error.isNullOrEmpty()) "bridge returned HTTP $status" else error
    }
}

/** Parses only the bridge activity fields; reasoning and tool output are never included. */
internal fun parseToolActivity(obj: JSONObject?): ToolActivity? {
    if (obj == null) return null
    val tool = jsonString(obj, "tool").trim()
    if (tool.isEmpty()) return null
    val label = jsonString(obj, "label").trim().ifEmpty { readableToolLabel(tool) }
    return ToolActivity(
        tool = tool,
        label = label,
        status = jsonString(obj, "status").trim(),
        input = shortActivityInput(jsonString(obj, "input")),
    )
}

internal fun jsonString(obj: JSONObject, key: String): String =
    if (obj.isNull(key)) "" else obj.optString(key)
