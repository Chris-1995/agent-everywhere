package de.hohlbein.agenteverywhere

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import de.hohlbein.agenteverywhere.shared.Message as SharedMessage
import de.hohlbein.agenteverywhere.shared.ModelInfo as SharedModelInfo
import de.hohlbein.agenteverywhere.shared.ModelRef as SharedModelRef
import de.hohlbein.agenteverywhere.shared.Session as SharedSession
import de.hohlbein.agenteverywhere.shared.SessionKind as SharedSessionKind

internal data class FakeMessage(
    val role: String,
    val text: String,
    val time: Long = 1_700_000_000_000L,
    val page: String? = null,
)

internal data class FakeOption(val id: String, val label: String, val hint: String? = null)

internal data class FakeInboxItem(val id: String, val text: String)

internal data class FakeQuestion(
    val id: String,
    val label: String,
    val options: List<FakeOption>,
    val recommended: String? = null,
)

internal data class FakeCard(
    val title: String,
    val subtitle: String = "",
    val questions: List<FakeQuestion>,
    val answers: MutableMap<String, String> = mutableMapOf(),
    var closed: Boolean = false,
)

internal data class FakeSession(
    val id: String,
    var title: String,
    val kind: String = "general",
    val messages: MutableList<FakeMessage> = mutableListOf(),
    val updated: Long = 1_700_000_000_000L,
    val pages: List<String> = emptyList(),
    val parentId: String? = null,
    val agent: String? = null,
    val status: String = "done",
)

internal data class FakeToolCall(
    val id: String,
    val command: String,
    val status: String,
    val output: String = "",
    val time: Long = 1_700_000_000_000L,
    val tool: String = "shell",
)

internal data class FakeTurn(
    val id: String,
    val sessionId: String,
    val text: String,
    val time: Long,
    val answer: String,
    var completed: Boolean = false,
)

internal data class RecordedRequest(
    val method: String,
    val path: String,
    val body: String,
    val query: String = "",
)

/** Loopback HTTP stand-in for the bridge. The real activity and HttpBridgeClient talk to it. */
internal class FakeBridgeServer {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sessions = mutableListOf<FakeSession>()
    private val cards = mutableMapOf<String, FakeCard>()
    private val channels = mutableMapOf<String, String>()
    private val turns = mutableMapOf<String, FakeTurn>()
    private val inboxItems = mutableMapOf<String, MutableList<FakeInboxItem>>()
    private val sessionModels = mutableMapOf<String, SharedModelRef>()
    private val toolCalls = mutableMapOf<String, List<FakeToolCall>>()
    private val models = listOf(
        SharedModelInfo(
            id = "deepseek-v4.1-flash",
            providerID = "opencode-go",
            name = "DeepSeek V4.1 Flash",
            variants = listOf("low", "high"),
        ),
        SharedModelInfo(
            id = "claude-sonnet",
            providerID = "anthropic",
            name = "Claude Sonnet",
            variants = listOf("low", "high"),
        ),
        SharedModelInfo(
            id = "savant-free",
            providerID = "opencode-free",
            name = "Savant Free",
        ),
    )
    private val nextSessionId = AtomicInteger(0)
    private val nextTurnId = AtomicInteger(0)

    @Volatile private var running = true
    @Volatile var sayGate: CountDownLatch? = null
    @Volatile var sayGateTimeoutSeconds: Long = 15
    // Keeps a blocked send's inbox item after the gate so a test can exercise
    // the pending list without racing the gate timeout.
    @Volatile var keepInboxAfterSay = false
    @Volatile var deleteGate: CountDownLatch? = null
    @Volatile var sessionListGate: CountDownLatch? = null
    @Volatile var historyGate: CountDownLatch? = null
    @Volatile var cardGate: CountDownLatch? = null
    @Volatile var failNextSessionList = false
    @Volatile var sayFailureStatus: Int? = null
    @Volatile var answerText = "Answer from bridge"
    @Volatile var streamingSay = false
    @Volatile var partialAnswer = ""
    @Volatile var finishStreamedTurn = false
    @Volatile var historyDelayMs: Long = 0
    @Volatile var cachePreviewDelay = false
    private var previewsWarmed = false

    val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    fun start(): FakeBridgeServer {
        thread(name = "fake-bridge", isDaemon = true) {
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(name = "fake-bridge-request", isDaemon = true) {
                    socket.use { serve(it) }
                }
            }
        }
        return this
    }

    fun stop() {
        running = false
        runCatching { serverSocket.close() }
    }

    @Synchronized
    fun addSession(session: FakeSession): FakeBridgeServer {
        sessions.add(session)
        previewsWarmed = false
        return this
    }

    @Synchronized
    fun resetPreviewCache() {
        previewsWarmed = false
    }

    @Synchronized
    fun setCard(sessionId: String, card: FakeCard): FakeBridgeServer {
        cards[sessionId] = card
        return this
    }

    @Synchronized
    fun setToolCalls(sessionId: String, calls: List<FakeToolCall>): FakeBridgeServer {
        toolCalls[sessionId] = calls
        return this
    }

    @Synchronized
    fun hasSession(sessionId: String): Boolean = sessions.any { it.id == sessionId }

    @Synchronized
    fun localSessions(): List<SharedSession> = sessions.map { session ->
        val card = cards[session.id]
        val kind = when {
            session.kind == "decision" && card != null && !card.closed -> SharedSessionKind.DECISION
            session.kind == "decision" -> SharedSessionKind.GENERAL
            else -> SharedSessionKind.fromWire(session.kind)
        }
        val children = sessions.filter { it.parentId == session.id }
        SharedSession(
            id = session.id,
            title = session.title,
            messages = session.messages.map {
                SharedMessage(it.role, it.text, it.time)
            },
            kind = kind,
            page = session.pages.lastOrNull(),
            updated = session.updated,
            pages = session.pages.map {
                de.hohlbein.agenteverywhere.shared.SessionPage(it)
            },
            parentId = session.parentId,
            agent = session.agent,
            status = session.status,
            childrenRunning = children.count { it.status == "running" },
            childrenCount = children.size,
        )
    }

    @Synchronized
    fun sessionTitles(): List<String> = sessions.map { it.title }

    private fun serve(socket: Socket) {
        socket.soTimeout = 10_000
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = readBytes(input, length)
        val body = String(bodyBytes, Charsets.UTF_8)
        val target = parts[1]
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val request = RecordedRequest(parts[0], path, body, query)
        requests.add(request)
        val (status, payload) = try {
            route(request)
        } catch (error: Exception) {
            status(400, "bad request: ${error.message}")
        }
        writeResponse(socket, status, payload)
    }

    private fun route(request: RecordedRequest): Pair<Int, String> {
        val method = request.method
        val path = request.path
        if (method == "GET" && path == "/models") {
            val array = JSONArray()
            models.forEach { model ->
                val variants = JSONArray()
                model.variants.forEach { variants.put(it) }
                array.put(
                    JSONObject()
                        .put("id", model.id)
                        .put("providerID", model.providerID)
                        .put("name", model.name)
                        .put("variants", variants)
                        .put("enabled", model.enabled),
                )
            }
            return 200 to JSONObject().put("models", array).toString()
        }
        if (method == "GET" && path == "/sessions") {
            sessionListGate?.await(15, TimeUnit.SECONDS)
            if (failNextSessionList) {
                failNextSessionList = false
                return status(503, "Bridge unavailable")
            }
            val historyLimit = request.query
                .split("&")
                .firstOrNull { it.startsWith("history=") }
                ?.removePrefix("history=")
                ?.toIntOrNull() ?: 0
            val limit = request.query
                .split("&")
                .firstOrNull { it.startsWith("limit=") }
                ?.removePrefix("limit=")
                ?.toIntOrNull() ?: 20
            val offset = request.query
                .split("&")
                .firstOrNull { it.startsWith("offset=") }
                ?.removePrefix("offset=")
                ?.toIntOrNull() ?: 0
            if (historyLimit > 0) {
                historyGate?.await(15, TimeUnit.SECONDS)
                delayPreviewLoad()
            }
            return 200 to sessionsJson(historyLimit, limit, offset)
        }
        if (method == "POST" && path == "/sessions") {
            val body = JSONObject(request.body)
            val id = "new-session-${nextSessionId.incrementAndGet()}"
            val title = body.optString("title")
            synchronized(this) {
                sessions.add(FakeSession(id = id, title = title))
                previewsWarmed = false
            }
            return 200 to JSONObject().put("id", id).toString()
        }
        if (method == "DELETE" && path.startsWith("/sessions/") && path.count { it == '/' } == 2) {
            deleteGate?.await(15, TimeUnit.SECONDS)
            val sessionId = path.removePrefix("/sessions/")
            val removed = synchronized(this) {
                cards.remove(sessionId)
                previewsWarmed = false
                sessions.removeAll { it.id == sessionId }
            }
            return if (removed) 200 to "{}" else status(404, "Unknown session")
        }
        val hashMatch = Regex("^/sessions/([^/]+)/history/hash$").matchEntire(path)
        if (method == "GET" && hashMatch != null) return historyHash(hashMatch.groupValues[1])
        val inboxMatch = Regex("^/sessions/([^/]+)/inbox/([^/]+)$").matchEntire(path)
        if (method == "DELETE" && inboxMatch != null) {
            return cancelInbox(inboxMatch.groupValues[1], inboxMatch.groupValues[2])
        }
        val treeMatch = Regex("^/sessions/([^/]+)/(tree|tools)$").matchEntire(path)
        if (method == "GET" && treeMatch != null) {
            val sessionId = treeMatch.groupValues[1]
            return if (treeMatch.groupValues[2] == "tree") {
                sessionTree(sessionId)
            } else {
                sessionTools(sessionId)
            }
        }
        val match = Regex("^/sessions/([^/]+)/(history|card|decision|say|channel|turn|model|inbox)$")
            .matchEntire(path) ?: return status(404, "Not found")
        val sessionId = match.groupValues[1]
        return when (match.groupValues[2]) {
            "history" -> history(sessionId, request.query)
            "card" -> card(sessionId)
            "decision" -> decision(sessionId, request.body)
            "say" -> say(sessionId, request.body)
            "channel" -> channel(sessionId, request.body)
            "turn" -> turn(sessionId, request.query)
            "model" -> model(sessionId, method, request.body)
            "inbox" -> inbox(sessionId)
            else -> status(404, "Not found")
        }
    }

    private fun inbox(sessionId: String): Pair<Int, String> {
        val items = synchronized(this) { inboxItems[sessionId].orEmpty().toList() }
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("text", item.text)
                    .put("delivery", "steer"),
            )
        }
        return 200 to JSONObject().put("items", array).toString()
    }

    private fun cancelInbox(sessionId: String, itemId: String): Pair<Int, String> {
        val removed = synchronized(this) {
            inboxItems[sessionId]?.removeAll { it.id == itemId } ?: false
        }
        return if (removed) {
            200 to JSONObject().put("cancelled", true).toString()
        } else {
            status(404, "Unknown inbox item")
        }
    }

    private fun delayPreviewLoad() {
        val delay = historyDelayMs
        if (delay <= 0) return
        if (cachePreviewDelay) {
            val skip = synchronized(this) {
                if (previewsWarmed) {
                    true
                } else {
                    previewsWarmed = true
                    false
                }
            }
            if (skip) return
        }
        Thread.sleep(delay)
    }

    @Synchronized
    private fun sessionTree(sessionId: String): Pair<Int, String> {
        val session = sessions.firstOrNull { it.id == sessionId }
            ?: return status(404, "Unknown session")
        val children = JSONArray()
        sessions.filter { it.parentId == sessionId }
            .sortedByDescending { it.updated }
            .forEach { children.put(sessionItem(it)) }
        return 200 to JSONObject()
            .put("session", sessionItem(session))
            .put("children", children)
            .put("depth_limit", 1)
            .toString()
    }

    @Synchronized
    private fun sessionTools(sessionId: String): Pair<Int, String> {
        val calls = JSONArray()
        toolCalls[sessionId].orEmpty().forEach { call ->
            calls.put(
                JSONObject()
                    .put("id", call.id)
                    .put("tool", call.tool)
                    .put("command", call.command)
                    .put("status", call.status)
                    .put("output", call.output)
                    .put("time", call.time),
            )
        }
        return 200 to JSONObject().put("tool_calls", calls).toString()
    }

    @Synchronized
    private fun sessionItem(session: FakeSession): JSONObject {
        val card = cards[session.id]
        val kind = when {
            session.kind == "decision" && card != null && !card.closed -> "decision"
            session.kind == "decision" -> "general"
            else -> session.kind
        }
        val children = sessions.filter { it.parentId == session.id }
        val item = JSONObject()
            .put("id", session.id)
            .put("title", session.title)
            .put("kind", kind)
            .put("updated", session.updated)
            .put("status", session.status)
            .put("children_running", children.count { it.status == "running" })
            .put("children_count", children.size)
        session.parentId?.let { item.put("parent_id", it) }
        session.agent?.let { item.put("agent", it) }
        return item
    }

    private fun model(sessionId: String, method: String, rawBody: String): Pair<Int, String> {
        if (method == "GET") {
            val ref = synchronized(this) { sessionModels[sessionId] }
                ?: SharedModelRef("deepseek-v4.1-flash", "opencode-go", "default")
            return 200 to modelRefJson(ref)
        }
        if (method == "POST") {
            val body = JSONObject(rawBody).getJSONObject("model")
            val ref = SharedModelRef(
                id = body.getString("id"),
                providerID = body.getString("providerID"),
                variant = if (body.has("variant")) body.getString("variant") else "default",
            )
            synchronized(this) { sessionModels[sessionId] = ref }
            return 200 to modelRefJson(ref)
        }
        return status(405, "Method not allowed")
    }

    private fun modelRefJson(ref: SharedModelRef): String =
        JSONObject()
            .put("id", ref.id)
            .put("providerID", ref.providerID)
            .put("variant", ref.variant ?: "default")
            .toString()

    private fun channel(sessionId: String, rawBody: String): Pair<Int, String> {
        val channel = JSONObject(rawBody).getString("channel")
        synchronized(this) { channels[sessionId] = channel }
        return 200 to JSONObject().put("channel", channel).toString()
    }

    private fun historyHash(sessionId: String): Pair<Int, String> {
        val session = synchronized(this) { sessions.firstOrNull { it.id == sessionId } }
            ?: return status(404, "Unknown session")
        val snapshot = synchronized(this) { session.messages.toList() }
        return 200 to JSONObject().put("hash", historyHashOf(snapshot)).toString()
    }

    private fun history(sessionId: String, query: String): Pair<Int, String> {
        historyGate?.await(15, TimeUnit.SECONDS)
        val session = synchronized(this) { sessions.firstOrNull { it.id == sessionId } }
            ?: return status(404, "Unknown session")
        if (historyDelayMs > 0) Thread.sleep(historyDelayMs)
        val snapshot = synchronized(this) { session.messages.toList() }
        val after = query.split("&")
            .firstOrNull { it.startsWith("after=") }
            ?.removePrefix("after=")
        if (after != null) {
            val current = historyHashOf(snapshot)
            if (after == current) {
                return 200 to JSONObject()
                    .put("changed", false)
                    .put("hash", current)
                    .put("messages", JSONArray())
                    .toString()
            }
            val prefixes = historyPrefixHashes(snapshot)
            val index = prefixes.indexOf(after)
            val limit = query.split("&")
                .firstOrNull { it.startsWith("limit=") }
                ?.removePrefix("limit=")
                ?.toIntOrNull() ?: 50
            if (index >= 0) {
                return 200 to JSONObject()
                    .put("changed", true)
                    .put("hash", current)
                    .put("reset", false)
                    .put("messages", messagesJson(snapshot.drop(index + 1)))
                    .toString()
            }
            val window = if (limit > 0) snapshot.takeLast(limit) else emptyList()
            return 200 to JSONObject()
                .put("changed", true)
                .put("hash", current)
                .put("reset", true)
                .put("messages", messagesJson(window))
                .toString()
        }
        return 200 to JSONObject()
            .put("messages", messagesJson(snapshot))
            .toString()
    }

    private fun messagesJson(messages: List<FakeMessage>): JSONArray {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(
                JSONObject()
                    .put("role", message.role)
                    .put("text", message.text)
                    .put("time", message.time)
                    .also { item -> message.page?.let { item.put("page", it) } },
            )
        }
        return array
    }

    private fun historyPrefixHashes(messages: List<FakeMessage>): List<String> {
        val digest = MessageDigest.getInstance("SHA-256")
        return messages.map { message ->
            val line = "${message.role}|${message.time}|${message.text}\n"
            digest.update(line.toByteArray(Charsets.UTF_8))
            val copy = digest.clone() as MessageDigest
            copy.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }

    private fun historyHashOf(messages: List<FakeMessage>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        messages.forEach { message ->
            val line = "${message.role}|${message.time}|${message.text}\n"
            digest.update(line.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun card(sessionId: String): Pair<Int, String> {
        cardGate?.await(15, TimeUnit.SECONDS)
        val card = synchronized(this) { cards[sessionId] } ?: return status(404, "No card")
        if (card.closed) return status(404, "Decision closed")
        return 200 to cardJson(card).toString()
    }

    private fun decision(sessionId: String, rawBody: String): Pair<Int, String> {
        val card = synchronized(this) { cards[sessionId] } ?: return status(404, "No card")
        if (card.closed) return status(404, "Decision closed")
        val body = JSONObject(rawBody)
        val questionId = body.getString("question")
        val optionId = body.getString("option")
        val end = body.optBoolean("end", false)
        synchronized(this) {
            card.answers[questionId] = optionId
            if (end) card.closed = true
        }
        return 200 to cardJson(card).toString()
    }

    private fun say(sessionId: String, rawBody: String): Pair<Int, String> {
        val text = JSONObject(rawBody).getString("text")
        // A blocked send stays in the inbox, like opencode's undelivered prompt.
        val item = FakeInboxItem("inbox-$text", text)
        synchronized(this) { inboxItems.getOrPut(sessionId) { mutableListOf() }.add(item) }
        try {
            sayGate?.await(sayGateTimeoutSeconds, TimeUnit.SECONDS)
        } finally {
            if (!keepInboxAfterSay) {
                synchronized(this) { inboxItems[sessionId]?.removeAll { it.id == item.id } }
            }
        }
        sayFailureStatus?.let { failure ->
            sayFailureStatus = null
            return status(failure, "Send failed")
        }
        val session = synchronized(this) { sessions.firstOrNull { it.id == sessionId } }
            ?: return status(404, "Unknown session")
        val time = 1_700_000_000_000L
        val answer = answerText
        if (streamingSay) {
            val turn = FakeTurn(
                id = "turn-${nextTurnId.incrementAndGet()}",
                sessionId = sessionId,
                text = text,
                time = time,
                answer = answer,
            )
            synchronized(this) { turns[sessionId] = turn }
            return 202 to pendingTurnJson(turn)
        }
        synchronized(this) {
            if (session.title.isBlank()) {
                session.title = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty()
            }
            session.messages.add(FakeMessage("user", text, time))
            session.messages.add(FakeMessage("assistant", answer, time))
            previewsWarmed = false
        }
        return 200 to JSONObject()
            .put("answer", answer)
            .put("time", time)
            .put(
                "user",
                JSONObject().put("text", text).put("time", time),
            )
            .toString()
    }

    private fun turn(sessionId: String, query: String): Pair<Int, String> {
        val turn = synchronized(this) { turns[sessionId] }
            ?: return status(404, "No turn")
        val wanted = query.split("&")
            .firstOrNull { it.startsWith("turn=") }
            ?.removePrefix("turn=")
        if (wanted != null && wanted != turn.id) return status(404, "No turn")
        if (!finishStreamedTurn) return 202 to pendingTurnJson(turn)
        synchronized(this) {
            if (!turn.completed) {
                turn.completed = true
                val session = sessions.firstOrNull { it.id == sessionId }
                if (session != null) {
                    if (session.title.isBlank()) {
                        session.title = turn.text.lineSequence()
                            .firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty()
                    }
                    session.messages.add(FakeMessage("user", turn.text, turn.time))
                    session.messages.add(FakeMessage("assistant", turn.answer, turn.time))
                    previewsWarmed = false
                }
            }
        }
        return 200 to JSONObject()
            .put("accepted", true)
            .put("answer", turn.answer)
            .put("time", turn.time)
            .put("user", JSONObject().put("text", turn.text).put("time", turn.time))
            .toString()
    }

    private fun pendingTurnJson(turn: FakeTurn): String =
        JSONObject()
            .put("accepted", true)
            .put("pending", true)
            .put("turn", turn.id)
            .put("partial", partialAnswer)
            .put("user", JSONObject().put("text", turn.text).put("time", turn.time))
            .toString()

    private fun sessionsJson(historyLimit: Int, limit: Int = 20, offset: Int = 0): String {
        val array = JSONArray()
        synchronized(this) {
            sessions
                .sortedByDescending { it.updated }
                .drop(offset.coerceAtLeast(0))
                .take(limit.coerceAtLeast(0))
                .forEach { session ->
                val item = sessionItem(session)
                if (session.pages.isNotEmpty()) {
                    val pages = JSONArray()
                    session.pages.forEach { url ->
                        pages.put(
                            JSONObject()
                                .put("url", url)
                                .put("title", "")
                                .put("updated", session.updated),
                        )
                    }
                    item.put("page", session.pages.last())
                    item.put("pages", pages)
                }
                if (historyLimit > 0) {
                    val messages = JSONArray()
                    session.messages.takeLast(historyLimit).forEach { message ->
                        messages.put(
                            JSONObject()
                                .put("role", message.role)
                                .put("text", message.text)
                                .put("time", message.time)
                                .also { item -> message.page?.let { item.put("page", it) } },
                        )
                    }
                    item.put("messages", messages)
                }
                array.put(item)
            }
        }
        return JSONObject().put("sessions", array).toString()
    }

    private fun cardJson(card: FakeCard): JSONObject {
        val questions = JSONArray()
        card.questions.forEach { question ->
            val options = JSONArray()
            question.options.forEach { option ->
                val item = JSONObject().put("id", option.id).put("label", option.label)
                option.hint?.let { item.put("hint", it) }
                options.put(item)
            }
            val item = JSONObject()
                .put("id", question.id)
                .put("label", question.label)
                .put("options", options)
            question.recommended?.let { item.put("recommended", it) }
            questions.put(item)
        }
        val answers = JSONObject()
        card.answers.forEach { (question, option) -> answers.put(question, option) }
        return JSONObject()
            .put("title", card.title)
            .put("subtitle", card.subtitle)
            .put("questions", questions)
            .put("answers", answers)
            .put("closed", card.closed)
    }

    private fun status(code: Int, message: String): Pair<Int, String> =
        code to JSONObject().put("error", message).toString()

    private fun writeResponse(socket: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(head.toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte == -1) {
                return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            }
            if (byte == '\n'.code) {
                val bytes = buffer.toByteArray()
                val length = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, length, Charsets.UTF_8)
            }
            buffer.write(byte)
        }
    }

    private fun readBytes(input: InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == length) bytes else bytes.copyOf(offset)
    }
}
