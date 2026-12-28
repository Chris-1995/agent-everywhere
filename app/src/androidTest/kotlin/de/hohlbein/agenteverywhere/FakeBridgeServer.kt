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
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import de.hohlbein.agenteverywhere.shared.BridgeProtocolCodec
import de.hohlbein.agenteverywhere.shared.DecisionCard as SharedDecisionCard
import de.hohlbein.agenteverywhere.shared.DecisionOption as SharedDecisionOption
import de.hohlbein.agenteverywhere.shared.DecisionQuestion as SharedDecisionQuestion
import de.hohlbein.agenteverywhere.shared.HistoryUpdate as SharedHistoryUpdate
import de.hohlbein.agenteverywhere.shared.Message as SharedMessage
import de.hohlbein.agenteverywhere.shared.ModelRef as SharedModelRef
import de.hohlbein.agenteverywhere.shared.Reply as SharedReply
import de.hohlbein.agenteverywhere.shared.Session as SharedSession
import de.hohlbein.agenteverywhere.shared.SessionKind as SharedSessionKind
import de.hohlbein.agenteverywhere.shared.SessionPage as SharedSessionPage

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
    private val modelsFixture = fixtureText("models.json")
    private val replyFixture = JSONObject(fixtureText("reply.json"))
    private val fixtureSessions = loadFixtureSessions("session-with-pages.json").toMutableList()
    private var fixtureSessionsActive = true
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
    @Volatile var answerText = replyFixture.getString("answer")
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

    private fun fixtureText(name: String): String {
        val context = InstrumentationRegistry.getInstrumentation().context
        return context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun loadFixtureSessions(name: String): List<SharedSession> =
        BridgeProtocolCodec.decodeSessions(JSONObject(fixtureText(name)))

    private fun replyJson(text: String, answer: String, time: Long): String {
        val reply = JSONObject(replyFixture.toString())
        reply.put("answer", answer)
        reply.put("time", time)
        val user = reply.optJSONObject("user") ?: JSONObject()
        user.put("text", text)
        user.put("time", time)
        reply.put("user", user)
        return reply.toString()
    }

    @Synchronized
    fun addSession(session: FakeSession): FakeBridgeServer {
        fixtureSessionsActive = false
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

    /** Appends an agent answer, as a turn finishing in the background would. */
    @Synchronized
    fun answer(sessionId: String, text: String, time: Long = System.currentTimeMillis()): FakeBridgeServer {
        sessions.firstOrNull { it.id == sessionId }?.messages?.add(FakeMessage("assistant", text, time))
        previewsWarmed = false
        return this
    }

    @Synchronized
    fun setToolCalls(sessionId: String, calls: List<FakeToolCall>): FakeBridgeServer {
        toolCalls[sessionId] = calls
        return this
    }

    @Synchronized
    fun hasSession(sessionId: String): Boolean =
        activeSharedSessions().any { it.id == sessionId }

    @Synchronized
    fun localSessions(): List<SharedSession> = activeSharedSessions()

    @Synchronized
    fun sessionTitles(): List<String> = activeSharedSessions().map { it.title }

    @Synchronized
    private fun activeSharedSessions(): List<SharedSession> =
        (if (fixtureSessionsActive) fixtureSessions else emptyList()) + sessions.map(::sharedSession)

    @Synchronized
    private fun activeFixtureIndex(sessionId: String): Int =
        if (fixtureSessionsActive) fixtureSessions.indexOfFirst { it.id == sessionId } else -1

    @Synchronized
    private fun sessionMessages(sessionId: String): List<SharedMessage>? {
        sessions.firstOrNull { it.id == sessionId }?.let { session ->
            return session.messages.map(::toSharedMessage)
        }
        val index = activeFixtureIndex(sessionId)
        return if (index >= 0) fixtureSessions[index].messages else null
    }

    @Synchronized
    private fun hasWritableSession(sessionId: String): Boolean =
        sessions.any { it.id == sessionId } || activeFixtureIndex(sessionId) >= 0

    @Synchronized
    private fun appendTurnMessages(sessionId: String, text: String, answer: String, time: Long): Boolean {
        val session = sessions.firstOrNull { it.id == sessionId }
        if (session != null) {
            if (session.title.isBlank()) {
                session.title = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty()
            }
            session.messages.add(FakeMessage("user", text, time))
            session.messages.add(FakeMessage("assistant", answer, time))
            previewsWarmed = false
            return true
        }
        val index = activeFixtureIndex(sessionId)
        if (index < 0) return false
        val current = fixtureSessions[index]
        fixtureSessions[index] = current.copy(
            title = current.title.ifBlank {
                text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty()
            },
            messages = current.messages +
                SharedMessage("user", text, time) +
                SharedMessage("assistant", answer, time),
        )
        previewsWarmed = false
        return true
    }

    private fun sharedSession(session: FakeSession): SharedSession {
        val card = cards[session.id]
        val kind = when {
            session.kind == "decision" && card != null && !card.closed -> SharedSessionKind.DECISION
            session.kind == "decision" -> SharedSessionKind.GENERAL
            else -> SharedSessionKind.fromWire(session.kind)
        }
        val children = sessions.filter { it.parentId == session.id }
        return SharedSession(
            id = session.id,
            title = session.title,
            messages = session.messages.map(::toSharedMessage),
            kind = kind,
            page = session.pages.lastOrNull(),
            updated = session.updated,
            pages = session.pages.map {
                SharedSessionPage(it, title = "", updated = session.updated)
            },
            parentId = session.parentId,
            agent = session.agent,
            status = session.status,
            childrenRunning = children.count { it.status == "running" },
            childrenCount = children.size,
        )
    }

    private fun toSharedMessage(message: FakeMessage): SharedMessage =
        SharedMessage(message.role, message.text, message.time, page = message.page)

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
            return 200 to modelsFixture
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
        val all = activeSharedSessions()
        val session = all.firstOrNull { it.id == sessionId }
            ?: return status(404, "Unknown session")
        val children = JSONArray()
        all.filter { it.parentId == sessionId }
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

    private fun sessionItem(session: SharedSession): JSONObject {
        val item = BridgeProtocolCodec.encodeSession(session.copy(messages = emptyList()))
        item.remove("messages")
        item.remove("page")
        item.remove("pages")
        if (!item.has("status")) item.put("status", "")
        if (!item.has("children_running")) item.put("children_running", 0)
        if (!item.has("children_count")) item.put("children_count", 0)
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
        val snapshot = sessionMessages(sessionId) ?: return status(404, "Unknown session")
        return 200 to JSONObject().put("hash", historyHashOf(snapshot)).toString()
    }

    private fun history(sessionId: String, query: String): Pair<Int, String> {
        historyGate?.await(15, TimeUnit.SECONDS)
        sessionMessages(sessionId) ?: return status(404, "Unknown session")
        if (historyDelayMs > 0) Thread.sleep(historyDelayMs)
        val snapshot = sessionMessages(sessionId) ?: return status(404, "Unknown session")
        val after = query.split("&")
            .firstOrNull { it.startsWith("after=") }
            ?.removePrefix("after=")
        if (after != null) {
            val current = historyHashOf(snapshot)
            if (after == current) {
                return 200 to BridgeProtocolCodec.encodeHistoryUpdate(
                    SharedHistoryUpdate(changed = false, hash = current, messages = emptyList()),
                ).toString()
            }
            val prefixes = historyPrefixHashes(snapshot)
            val index = prefixes.indexOf(after)
            val limit = query.split("&")
                .firstOrNull { it.startsWith("limit=") }
                ?.removePrefix("limit=")
                ?.toIntOrNull() ?: 50
            if (index >= 0) {
                return 200 to BridgeProtocolCodec.encodeHistoryUpdate(
                    SharedHistoryUpdate(
                        changed = true,
                        hash = current,
                        messages = snapshot.drop(index + 1),
                        reset = false,
                    ),
                ).toString()
            }
            val window = if (limit > 0) snapshot.takeLast(limit) else emptyList()
            return 200 to BridgeProtocolCodec.encodeHistoryUpdate(
                SharedHistoryUpdate(
                    changed = true,
                    hash = current,
                    messages = window,
                    reset = true,
                ),
            ).toString()
        }
        return 200 to JSONObject()
            .put("messages", messagesJson(snapshot))
            .toString()
    }

    private fun messagesJson(messages: List<SharedMessage>): JSONArray =
        BridgeProtocolCodec.encodeMessages(messages)

    private fun historyPrefixHashes(messages: List<SharedMessage>): List<String> {
        val digest = MessageDigest.getInstance("SHA-256")
        return messages.map { message ->
            val line = "${message.role}|${message.time}|${message.text}\n"
            digest.update(line.toByteArray(Charsets.UTF_8))
            val copy = digest.clone() as MessageDigest
            copy.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }

    private fun historyHashOf(messages: List<SharedMessage>): String {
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
        if (!hasWritableSession(sessionId)) return status(404, "Unknown session")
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
        appendTurnMessages(sessionId, text, answer, time)
        return 200 to replyJson(text, answer, time)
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
                appendTurnMessages(sessionId, turn.text, turn.answer, turn.time)
            }
        }
        return 200 to replyJson(turn.text, turn.answer, turn.time)
    }

    private fun pendingTurnJson(turn: FakeTurn): String =
        JSONObject()
            .put("accepted", true)
            .put("pending", true)
            .put("turn", turn.id)
            .put("partial", partialAnswer)
            .put("user", BridgeProtocolCodec.encodeMessage(SharedMessage("user", turn.text, turn.time)))
            .toString()

    private fun sessionsJson(historyLimit: Int, limit: Int = 20, offset: Int = 0): String {
        val array = JSONArray()
        activeSharedSessions()
            .sortedByDescending { it.updated }
            .drop(offset.coerceAtLeast(0))
            .take(limit.coerceAtLeast(0))
            .forEach { session ->
                val item = BridgeProtocolCodec.encodeSession(session)
                if (historyLimit > 0) {
                    item.put(
                        "messages",
                        BridgeProtocolCodec.encodeMessages(session.messages.takeLast(historyLimit)),
                    )
                } else {
                    item.remove("messages")
                }
                array.put(item)
            }
        return JSONObject().put("sessions", array).toString()
    }

    private fun cardJson(card: FakeCard): JSONObject =
        BridgeProtocolCodec.encodeDecisionCard(
            SharedDecisionCard(
                title = card.title,
                subtitle = card.subtitle,
                questions = card.questions.map { question ->
                    SharedDecisionQuestion(
                        id = question.id,
                        label = question.label,
                        options = question.options.map { option ->
                            SharedDecisionOption(option.id, option.label, option.hint)
                        },
                        recommended = question.recommended,
                    )
                },
                answers = card.answers.toMap(),
                closed = card.closed,
            ),
        )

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
