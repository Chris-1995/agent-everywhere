package de.hohlbein.agenteverywhere.shared

import org.json.JSONArray
import org.json.JSONObject

/**
 * Encode/decode for the bridge wire format.
 *
 * Owns the JSON shape of Session, Message, SessionPage, HistoryUpdate, HistoryPage,
 * DecisionCard, CarPage, ModelInfo, PendingTurn and Reply. The decode rules match the
 * Python bridge and the fixture set in `fixtures/bridge/`, which both the Python tests
 * and the Kotlin tests read.
 */
object BridgeProtocolCodec {
    // ---------------------------------------------------------------- helpers

    private fun optionalString(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).ifBlank { null }

    fun jsonString(obj: JSONObject, key: String): String =
        if (obj.isNull(key)) "" else obj.optString(key)

    // --------------------------------------------------------------- activity

    /** Parses only the bridge activity fields; reasoning and tool output are never included. */
    fun decodeToolActivity(obj: JSONObject?): ToolActivity? {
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

    fun encodeToolActivity(activity: ToolActivity): JSONObject = JSONObject()
        .put("tool", activity.tool)
        .put("label", activity.label)
        .put("status", activity.status)
        .put("input", activity.input)

    // ---------------------------------------------------------------- message

    fun decodeMessage(item: JSONObject): Message = Message(
        role = item.optString("role"),
        text = item.optString("text"),
        time = item.optLong("time", 0L),
        agent = optionalString(item, "agent"),
        activity = decodeToolActivity(item.optJSONObject("activity")),
        page = optionalString(item, "page"),
    )

    fun encodeMessage(message: Message): JSONObject {
        val item = JSONObject()
            .put("role", message.role)
            .put("text", message.text)
            .put("time", message.time)
        message.agent?.let { item.put("agent", it) }
        message.activity?.let { item.put("activity", encodeToolActivity(it)) }
        message.page?.let { item.put("page", it) }
        return item
    }

    fun decodeMessages(array: JSONArray?): List<Message> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let(::decodeMessage)
            }
        }

    fun encodeMessages(messages: List<Message>): JSONArray {
        val array = JSONArray()
        messages.forEach { array.put(encodeMessage(it)) }
        return array
    }

    // ----------------------------------------------------------- session page

    fun decodeSessionPage(item: JSONObject): SessionPage? {
        val url = optionalString(item, "url")
        if (url.isNullOrBlank()) return null
        return SessionPage(
            url = url,
            title = optionalString(item, "title") ?: "",
            updated = item.optLong("updated", 0L),
        )
    }

    fun encodeSessionPage(page: SessionPage): JSONObject = JSONObject()
        .put("url", page.url)
        .put("title", page.title)
        .put("updated", page.updated)

    fun decodeSessionPages(array: JSONArray?): List<SessionPage> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let(::decodeSessionPage)
            }
        }

    fun encodeSessionPages(pages: List<SessionPage>): JSONArray {
        val array = JSONArray()
        pages.forEach { array.put(encodeSessionPage(it)) }
        return array
    }

    // ---------------------------------------------------------------- session

    fun decodeSession(item: JSONObject, fallbackId: String = ""): Session {
        val pages = decodeSessionPages(item.optJSONArray("pages"))
        return Session(
            id = optionalString(item, "id") ?: fallbackId,
            title = item.optString("title", ""),
            messages = decodeMessages(item.optJSONArray("messages")),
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

    fun encodeSession(session: Session): JSONObject {
        val item = JSONObject()
            .put("id", session.id)
            .put("title", session.title)
            .put("kind", session.kind.wire)
            .put("updated", session.updated)
            .put("messages", encodeMessages(session.messages))
        session.page?.let { item.put("page", it) }
        if (session.pages.isNotEmpty()) {
            item.put("pages", encodeSessionPages(session.pages))
        }
        session.parentId?.let { item.put("parent_id", it) }
        session.agent?.let { item.put("agent", it) }
        if (session.status.isNotEmpty()) item.put("status", session.status)
        if (session.childrenRunning != 0) item.put("children_running", session.childrenRunning)
        if (session.childrenCount != 0) item.put("children_count", session.childrenCount)
        return item
    }

    fun decodeSessions(raw: JSONObject): List<Session> {
        val array = raw.optJSONArray("sessions") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            if (item.optString("id").isEmpty()) null else decodeSession(item)
        }
    }

    fun encodeSessions(sessions: List<Session>): JSONObject {
        val array = JSONArray()
        sessions.forEach { array.put(encodeSession(it)) }
        return JSONObject().put("sessions", array)
    }

    // --------------------------------------------------------- history update

    fun decodeHistoryUpdate(obj: JSONObject): HistoryUpdate = HistoryUpdate(
        changed = obj.optBoolean("changed", true),
        hash = optionalString(obj, "hash"),
        messages = decodeMessages(obj.optJSONArray("messages")),
        reset = obj.optBoolean("reset", false),
    )

    fun encodeHistoryUpdate(update: HistoryUpdate): JSONObject = JSONObject()
        .put("changed", update.changed)
        .put("hash", update.hash ?: JSONObject.NULL)
        .put("messages", encodeMessages(update.messages))
        .put("reset", update.reset)

    // ---------------------------------------------------------- history page

    fun decodeHistoryPage(obj: JSONObject): HistoryPage {
        val next = optionalString(obj, "next")
        return HistoryPage(
            messages = decodeMessages(obj.optJSONArray("messages")),
            next = next,
            hasMore = next != null && obj.optBoolean("has_more", false),
        )
    }

    fun encodeHistoryPage(page: HistoryPage): JSONObject = JSONObject()
        .put("messages", encodeMessages(page.messages))
        .put("next", page.next ?: JSONObject.NULL)
        .put("has_more", page.hasMore)

    // ---------------------------------------------------------- decision card

    fun decodeDecisionCard(obj: JSONObject): DecisionCard {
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

    fun encodeDecisionCard(card: DecisionCard): JSONObject {
        val questions = JSONArray()
        card.questions.forEach { question ->
            val item = JSONObject()
                .put("id", question.id)
                .put("label", question.label)
            question.recommended?.let { item.put("recommended", it) }
            val options = JSONArray()
            question.options.forEach { option ->
                val entry = JSONObject()
                    .put("id", option.id)
                    .put("label", option.label)
                option.hint?.let { entry.put("hint", it) }
                options.put(entry)
            }
            item.put("options", options)
            questions.put(item)
        }
        val answers = JSONObject()
        card.answers.forEach { (key, value) -> answers.put(key, value) }
        return JSONObject()
            .put("title", card.title)
            .put("subtitle", card.subtitle)
            .put("questions", questions)
            .put("answers", answers)
            .put("closed", card.closed)
    }

    // -------------------------------------------------------------- car page

    fun decodeCarPage(obj: JSONObject): CarPage {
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
                    items = decodeCarPageRows(item.optJSONArray("items")),
                )
                "radio" -> CarPageBlock.Radio(
                    id = item.optString("id"),
                    label = item.optString("label"),
                    options = decodeCarPageOptions(item.optJSONArray("options")),
                )
                "buttons" -> CarPageBlock.Buttons(
                    id = item.optString("id"),
                    items = decodeCarPageButtons(item.optJSONArray("items")),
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
            url = jsonString(obj, "url"),
            title = jsonString(obj, "title"),
            blocks = blocks,
            fallback = jsonString(obj, "fallback"),
            phoneHint = jsonString(obj, "phone_hint").ifBlank { CAR_PAGE_PHONE_HINT },
            rows = decodeCarPageRows(obj.optJSONArray("rows")),
        )
    }

    fun encodeCarPage(page: CarPage): JSONObject {
        val blocks = JSONArray()
        page.blocks.forEach { block ->
            val item = when (block) {
                is CarPageBlock.Text -> JSONObject()
                    .put("type", "text")
                    .put("id", block.id)
                    .put("text", block.text)
                    .put("heading", block.heading)
                is CarPageBlock.Rows -> JSONObject()
                    .put("type", "rows")
                    .put("id", block.id)
                    .put("label", block.label)
                    .put(
                        "items",
                        JSONArray().apply {
                            block.items.forEach { row -> put(encodeCarPageRow(row)) }
                        },
                    )
                is CarPageBlock.Radio -> JSONObject()
                    .put("type", "radio")
                    .put("id", block.id)
                    .put("label", block.label)
                    .put(
                        "options",
                        JSONArray().apply {
                            block.options.forEach { option ->
                                put(
                                    JSONObject()
                                        .put("id", option.id)
                                        .put("label", option.label)
                                        .put("text", option.text)
                                        .put("selected", option.selected),
                                )
                            }
                        },
                    )
                is CarPageBlock.Buttons -> JSONObject()
                    .put("type", "buttons")
                    .put("id", block.id)
                    .put(
                        "items",
                        JSONArray().apply {
                            block.items.forEach { button ->
                                put(
                                    JSONObject()
                                        .put("id", button.id)
                                        .put("label", button.label)
                                        .put("enabled", button.enabled),
                                )
                            }
                        },
                    )
                is CarPageBlock.Input -> JSONObject()
                    .put("type", "input")
                    .put("id", block.id)
                    .put("label", block.label)
                    .put("value", block.value)
                    .put("placeholder", block.placeholder)
                    .put("multiline", block.multiline)
                is CarPageBlock.Image -> JSONObject()
                    .put("type", "image")
                    .put("id", block.id)
                    .put("url", block.url)
                    .put("alt", block.alt)
            }
            blocks.put(item)
        }
        val obj = JSONObject()
            .put("url", page.url)
            .put("title", page.title)
            .put("blocks", blocks)
            .put("fallback", page.fallback)
            .put("phone_hint", page.phoneHint)
        if (page.rows.isNotEmpty()) {
            obj.put("rows", JSONArray().apply { page.rows.forEach { put(encodeCarPageRow(it)) } })
        }
        return obj
    }

    private fun decodeCarPageRows(array: JSONArray?): List<CarPageRow> =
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

    private fun encodeCarPageRow(row: CarPageRow): JSONObject {
        val obj = JSONObject()
            .put("id", row.id)
            .put("title", row.title)
            .put("text", row.text)
        if (row.action.isNotEmpty()) obj.put("action", row.action)
        if (row.element.isNotEmpty()) obj.put("element", row.element)
        if (row.option.isNotEmpty()) obj.put("option", row.option)
        if (!row.enabled) obj.put("enabled", false)
        if (row.imageUrl.isNotEmpty()) obj.put("image", row.imageUrl)
        if (row.mic) obj.put("mic", true)
        return obj
    }

    private fun decodeCarPageOptions(array: JSONArray?): List<CarPageOption> =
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

    private fun decodeCarPageButtons(array: JSONArray?): List<CarPageButton> =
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

    // -------------------------------------------------------------- model info

    fun decodeModelInfo(item: JSONObject): ModelInfo? {
        val id = item.optString("id").trim()
        val provider = item.optString("providerID").trim()
        if (id.isEmpty() || provider.isEmpty()) return null
        val variantsJson = item.optJSONArray("variants")
        val variants = buildList {
            if (variantsJson != null) {
                for (variantIndex in 0 until variantsJson.length()) {
                    val variant = variantsJson.optString(variantIndex).trim()
                    if (variant.isNotEmpty() && variant !in this) add(variant)
                }
            }
        }
        return ModelInfo(
            id = id,
            providerID = provider,
            name = item.optString("name").trim().ifEmpty { id },
            variants = variants,
            enabled = item.optBoolean("enabled", true),
        )
    }

    fun encodeModelInfo(model: ModelInfo): JSONObject = JSONObject()
        .put("id", model.id)
        .put("providerID", model.providerID)
        .put("name", model.name)
        .put("variants", JSONArray().apply { model.variants.forEach { put(it) } })
        .put("enabled", model.enabled)

    fun decodeModels(obj: JSONObject): List<ModelInfo> {
        val array = obj.optJSONArray("models") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::decodeModelInfo)
        }
    }

    fun encodeModels(models: List<ModelInfo>): JSONObject {
        val array = JSONArray()
        models.forEach { array.put(encodeModelInfo(it)) }
        return JSONObject().put("models", array)
    }

    // ------------------------------------------------------------ pending turn

    /** Decodes `GET /sessions/<id>/turn`; null when no turn is pending. */
    fun decodePendingTurn(obj: JSONObject): PendingTurn? {
        if (!obj.optBoolean("pending", false)) return null
        return PendingTurn(decodeToolActivity(obj.optJSONObject("activity")))
    }

    fun encodePendingTurn(turn: PendingTurn): JSONObject {
        val obj = JSONObject().put("pending", true)
        turn.activity?.let { obj.put("activity", encodeToolActivity(it)) }
        return obj
    }

    // ------------------------------------------------------------------ reply

    fun decodeReply(obj: JSONObject, fallbackUserText: String = ""): Reply {
        val user = obj.optJSONObject("user") ?: JSONObject()
        return Reply(
            answer = obj.optString("answer"),
            user = Message(
                role = "user",
                text = user.optString("text", fallbackUserText),
                time = user.optLong("time", 0L),
                page = optionalString(user, "page"),
            ),
            time = obj.optLong("time", 0L),
            page = optionalString(obj, "page"),
        )
    }

    fun encodeReply(reply: Reply): JSONObject {
        val user = JSONObject()
            .put("text", reply.user.text)
            .put("time", reply.user.time)
        reply.user.page?.let { user.put("page", it) }
        val obj = JSONObject()
            .put("answer", reply.answer)
            .put("user", user)
            .put("time", reply.time)
        reply.page?.let { obj.put("page", it) }
        return obj
    }

    // ------------------------------------------------------------ tool calls

    fun decodeToolCalls(array: JSONArray?): List<SessionToolCall> =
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

    fun decodeToolCallsResponse(obj: JSONObject): List<SessionToolCall> =
        decodeToolCalls(obj.optJSONArray("tool_calls"))

    fun decodeSessionDetail(obj: JSONObject, fallbackId: String = ""): SessionDetail =
        SessionDetail(
            session = decodeSession(obj, fallbackId),
            toolCalls = decodeToolCalls(obj.optJSONArray("tool_calls")),
        )

    fun decodeSessionTree(obj: JSONObject, fallbackId: String = ""): SessionTree? {
        val session = obj.optJSONObject("session")?.let { decodeSession(it, fallbackId) }
            ?: return null
        val childrenArray = obj.optJSONArray("children") ?: JSONArray()
        val children = (0 until childrenArray.length()).mapNotNull { index ->
            childrenArray.optJSONObject(index)?.let { decodeSession(it) }
        }
        val callsObj = obj.optJSONObject("tool_calls") ?: JSONObject()
        val toolCalls = callsObj.keys().asSequence().associateWith { key ->
            decodeToolCalls(callsObj.optJSONArray(key))
        }
        return SessionTree(
            session = session,
            children = children,
            toolCalls = toolCalls,
            depthLimit = obj.optInt("depth_limit", 1),
        )
    }

    // ----------------------------------------------------------- HTTP slices

    fun parseObject(raw: String): JSONObject = JSONObject(raw)

    fun hasSessionPreviews(obj: JSONObject): Boolean {
        val array = obj.optJSONArray("sessions") ?: return false
        return (0 until array.length()).any { index ->
            array.optJSONObject(index)?.has("messages") == true
        }
    }

    fun decodeHistoryMessages(obj: JSONObject): List<Message> =
        decodeMessages(obj.optJSONArray("messages"))

    fun decodeSessionId(obj: JSONObject): String? = optionalString(obj, "id")

    fun decodeHistoryHash(obj: JSONObject): String? = optionalString(obj, "hash")

    fun decodeHistoryUpdateResponse(obj: JSONObject): HistoryUpdate? =
        if (!obj.has("changed")) null else decodeHistoryUpdate(obj)

    fun decodeHistoryPageResponse(obj: JSONObject): HistoryPage? =
        if (!obj.has("next") || !obj.has("has_more")) null else decodeHistoryPage(obj)

    fun isPending(obj: JSONObject): Boolean = obj.optBoolean("pending", false)

    fun decodeTurnId(obj: JSONObject): String = jsonString(obj, "turn")

    fun decodePartialText(obj: JSONObject): String = jsonString(obj, "partial")

    fun decodeActivityField(obj: JSONObject): ToolActivity? =
        decodeToolActivity(obj.optJSONObject("activity"))

    fun decodeError(raw: String?): String? =
        runCatching { parseObject(raw.orEmpty()).optString("error") }.getOrNull()

    fun encodeCreateSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): JSONObject {
        val body = JSONObject()
            .put("title", title)
            .put("agent", agent)
        if (channel != null) body.put("channel", channel)
        if (device != null) body.put("device", device)
        return body
    }

    fun encodeSay(text: String): JSONObject = JSONObject().put("text", text)

    fun encodeDecision(questionId: String, optionId: String, end: Boolean): JSONObject =
        JSONObject()
            .put("question", questionId)
            .put("option", optionId)
            .put("end", end)

    fun encodeChannel(channel: String): JSONObject = JSONObject().put("channel", channel)

    fun encodeCarPageInteraction(
        elementId: String,
        action: String,
        value: String?,
        url: String?,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): JSONObject {
        val body = JSONObject()
            .put("element", elementId)
            .put("action", action)
        if (value != null) body.put("value", value)
        if (!url.isNullOrBlank()) body.put("url", url.trim())
        putCarPageForm(body, inputs, radios)
        return body
    }

    fun encodeCarPageRefresh(
        url: String?,
        inputs: Map<String, String> = emptyMap(),
        radios: Map<String, String> = emptyMap(),
    ): JSONObject {
        val body = JSONObject()
        if (!url.isNullOrBlank()) body.put("url", url.trim())
        putCarPageForm(body, inputs, radios)
        return body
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

    fun decodeModelRef(obj: JSONObject): ModelRef? {
        val id = obj.optString("id").trim()
        val provider = obj.optString("providerID").trim()
        if (id.isEmpty() || provider.isEmpty()) return null
        return ModelRef(
            id = id,
            providerID = provider,
            variant = optionalString(obj, "variant"),
        )
    }

    fun encodeSwitchModel(model: ModelRef): JSONObject {
        val ref = JSONObject()
            .put("id", model.id)
            .put("providerID", model.providerID)
        val variant = model.variant?.trim().orEmpty()
        if (variant.isNotEmpty() && variant != "default") ref.put("variant", variant)
        return JSONObject().put("model", ref)
    }

    // ---------------------------------------------------------- chat cache file

    fun decodeChatCache(obj: JSONObject): ChatCache {
        val messagesJson = obj.optJSONArray("messages") ?: error("messages missing")
        val messages = (0 until messagesJson.length()).map { index ->
            val item = messagesJson.optJSONObject(index) ?: error("message not an object")
            val role = item.opt("role") as? String ?: error("role missing")
            val text = item.opt("text") as? String ?: error("text missing")
            if (role.isBlank()) error("role blank")
            val time = if (item.has("time")) {
                (item.opt("time") as? Number)?.toLong() ?: error("time invalid")
            } else {
                0L
            }
            Message(
                role = role,
                text = text,
                time = time,
                agent = item.optString("agent").takeIf { it.isNotBlank() },
                activity = decodeToolActivity(item.optJSONObject("activity")),
                page = item.optString("page").takeIf { it.isNotBlank() },
            )
        }
        return ChatCache(
            hash = if (obj.isNull("hash")) null else obj.optString("hash").takeIf { it.isNotBlank() },
            messages = messages,
            olderNext = if (obj.isNull("olderNext")) {
                null
            } else {
                obj.optString("olderNext").takeIf { it.isNotBlank() }
            },
            olderExhausted = obj.optBoolean("olderExhausted", false),
        )
    }

    fun encodeChatCache(cache: ChatCache): JSONObject {
        val messages = encodeMessages(cache.messages)
        return JSONObject()
            .put("hash", cache.hash ?: JSONObject.NULL)
            .put("messages", messages)
            .put("olderNext", cache.olderNext ?: JSONObject.NULL)
            .put("olderExhausted", cache.olderExhausted)
    }

    // ----------------------------------------------------------- chat list file

    fun decodeChatListEntries(obj: JSONObject): List<ChatListEntry> {
        val array = obj.optJSONArray("entries") ?: error("entries missing")
        return (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("entry not an object")
            val sessionId = item.optString("sessionId")
            if (sessionId.isBlank()) error("sessionId missing")
            ChatListEntry(
                sessionId = sessionId,
                title = item.optString("title", ""),
                preview = item.optString("preview", ""),
                time = if (item.has("time")) {
                    (item.opt("time") as? Number)?.toLong() ?: error("time invalid")
                } else {
                    0L
                },
                kind = SessionKind.fromWire(item.optString("kind")),
                page = if (item.isNull("page")) {
                    null
                } else {
                    item.optString("page").takeIf { it.isNotBlank() }
                },
                pages = decodeStoredPages(item.optJSONArray("pages")),
            ).applyMeta(
                SessionMeta(
                    parentId = if (item.isNull("parentId")) {
                        null
                    } else {
                        item.optString("parentId").takeIf { it.isNotBlank() }
                    },
                    agent = if (item.isNull("agent")) {
                        null
                    } else {
                        item.optString("agent").takeIf { it.isNotBlank() }
                    },
                    status = item.optString("status", ""),
                    childrenRunning = item.optInt("childrenRunning", 0),
                    childrenCount = item.optInt("childrenCount", 0),
                ),
            )
        }
    }

    private fun decodeStoredPages(array: JSONArray?): List<SessionPage> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url")
                if (url.isBlank()) {
                    null
                } else {
                    SessionPage(
                        url = url,
                        title = item.optString("title", ""),
                        updated = if (item.has("updated")) {
                            (item.opt("updated") as? Number)?.toLong() ?: 0L
                        } else {
                            0L
                        },
                    )
                }
            }
        }

    fun encodeChatListEntries(entries: List<ChatListEntry>): JSONObject {
        val array = JSONArray()
        entries.forEach { entry ->
            val item = JSONObject()
                .put("sessionId", entry.sessionId)
                .put("title", entry.title)
                .put("preview", entry.preview)
                .put("time", entry.time)
                .put("kind", entry.kind.wire)
            entry.page?.let { item.put("page", it) }
            val meta = entry.meta()
            meta.parentId?.let { item.put("parentId", it) }
            meta.agent?.let { item.put("agent", it) }
            if (meta.status.isNotBlank()) item.put("status", meta.status)
            if (meta.childrenRunning != 0) item.put("childrenRunning", meta.childrenRunning)
            if (meta.childrenCount != 0) item.put("childrenCount", meta.childrenCount)
            if (entry.pages.isNotEmpty()) {
                item.put("pages", encodeSessionPages(entry.pages))
            }
            array.put(item)
        }
        return JSONObject().put("entries", array)
    }

    // -------------------------------------------------------- model recents file

    fun decodeModelRecents(obj: JSONObject): List<ModelRef> {
        val array = obj.optJSONArray("models") ?: error("models missing")
        return (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("model not an object")
            val id = item.optString("id").trim()
            val provider = item.optString("providerID").trim()
            if (id.isEmpty() || provider.isEmpty()) error("model missing id")
            ModelRef(
                id = id,
                providerID = provider,
                variant = if (item.isNull("variant")) {
                    null
                } else {
                    item.optString("variant").trim().takeIf { it.isNotEmpty() }
                },
            )
        }
    }

    fun encodeModelRecents(models: List<ModelRef>): JSONObject {
        val array = JSONArray()
        models.forEach { model ->
            val item = JSONObject()
                .put("id", model.id)
                .put("providerID", model.providerID)
            model.variant?.let { item.put("variant", it) }
            array.put(item)
        }
        return JSONObject().put("models", array)
    }

    // ---------------------------------------------------------- answer seen file

    fun decodeAnswerSeen(obj: JSONObject): AnswerSeen {
        val answers = obj.optJSONObject("answers") ?: return AnswerSeen()
        val loaded = mutableMapOf<String, String>()
        for (key in answers.keys()) {
            val value = answers.optString(key)
            if (value.isNotEmpty()) loaded[key] = value
        }
        return AnswerSeen(loaded)
    }

    fun encodeAnswerSeen(seen: AnswerSeen): JSONObject {
        val answers = JSONObject()
        seen.answers.forEach { (sessionId, fingerprint) -> answers.put(sessionId, fingerprint) }
        return JSONObject().put("answers", answers)
    }
}
