package de.hohlbein.agenteverywhere.shared

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

private data class RecordedRequest(
    val method: String,
    val path: String,
    val body: String,
    val query: String = "",
    val contentType: String = "",
    val bodyBytes: ByteArray = ByteArray(0),
)

private class BridgeStub(
    private val status: Int = 200,
    private val body: String = """{"id":"ses_new"}""",
    private val routes: Map<String, Pair<Int, String>> = emptyMap(),
) {
    val requests = mutableListOf<RecordedRequest>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url: String = "http://127.0.0.1:${server.address.port}"

    init {
        server.createContext("/") { exchange ->
            val requestBytes = exchange.requestBody.readBytes()
            val requestBody = String(requestBytes, Charsets.UTF_8)
            val request = RecordedRequest(
                exchange.requestMethod,
                exchange.requestURI.path,
                requestBody,
                exchange.requestURI.rawQuery.orEmpty(),
                exchange.requestHeaders.getFirst("Content-Type").orEmpty(),
                requestBytes,
            )
            requests += request
            val (responseStatus, responseBody) = routes[request.path] ?: (status to this.body)
            val bytes = responseBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(responseStatus, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    fun close() = server.stop(0)
}

private fun <T> withStub(
    status: Int = 200,
    body: String = """{"id":"ses_new"}""",
    routes: Map<String, Pair<Int, String>> = emptyMap(),
    block: (BridgeStub) -> T,
): T {
    val stub = BridgeStub(status, body, routes)
    return try {
        block(stub)
    } finally {
        stub.close()
    }
}

private fun bridgeFixture(name: String): JSONObject {
    var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (dir != null) {
        val candidate = File(dir, "fixtures/bridge")
        if (File(dir, "settings.gradle.kts").isFile && candidate.isDirectory) {
            return JSONObject(File(candidate, name).readText(Charsets.UTF_8))
        }
        dir = dir.parentFile
    }
    error("fixtures/bridge not found from ${System.getProperty("user.dir")}")
}

class HttpBridgeClientTest {
    @Test
    fun createSessionPostsTitleAndAgentWithoutNullOptionals() = withStub { stub ->
        val id = HttpBridgeClient(stub.url).createSession("Treadmill question")

        assertEquals("ses_new", id)
        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions", request.path)
        val json = JSONObject(request.body)
        assertEquals(setOf("title", "agent"), json.keys().asSequence().toSet())
        assertEquals("Treadmill question", json.getString("title"))
        assertEquals("general", json.getString("agent"))
    }

    @Test
    fun createSessionKeepsEmptyTitleWithoutVoiceFallback() = withStub { stub ->
        val id = HttpBridgeClient(stub.url).createSession(title = "", channel = "phone")

        assertEquals("ses_new", id)
        val json = JSONObject(stub.requests.single().body)
        assertEquals("", json.getString("title"))
        assertEquals("phone", json.getString("channel"))
        assertEquals("general", json.getString("agent"))
    }

    @Test
    fun createSessionPostsOptionalChannelDeviceAndAgent() = withStub { stub ->
        val id = HttpBridgeClient(stub.url).createSession(
            title = "Nightly run",
            channel = "car",
            device = "head unit",
            agent = "work",
        )

        assertEquals("ses_new", id)
        val json = JSONObject(stub.requests.single().body)
        assertEquals(setOf("title", "agent", "channel", "device"), json.keys().asSequence().toSet())
        assertEquals("Nightly run", json.getString("title"))
        assertEquals("car", json.getString("channel"))
        assertEquals("head unit", json.getString("device"))
        assertEquals("work", json.getString("agent"))
    }

    @Test
    fun createSessionMapsNon2xxErrorText() = withStub(
        status = 502,
        body = """{"error":"model unavailable"}""",
    ) { stub ->
        val error = assertFailsWith<BridgeResponseException> {
            HttpBridgeClient(stub.url).createSession("Treadmill question")
        }

        assertEquals(502, error.status)
        assertEquals("model unavailable", error.message)
    }

    @Test
    fun createSessionMaps404ErrorText() = withStub(
        status = 404,
        body = """{"error":"unknown path"}""",
    ) { stub ->
        val error = assertFailsWith<BridgeResponseException> {
            HttpBridgeClient(stub.url).createSession("Treadmill question")
        }

        assertEquals(404, error.status)
        assertEquals("unknown path", error.message)
    }

    @Test
    fun createSessionRejectsInvalidJson() {
        withStub(body = "{not json") { stub ->
            assertFailsWith<BridgeResponseException> {
                HttpBridgeClient(stub.url).createSession("Treadmill question")
            }
        }
    }

    @Test
    fun createSessionRejectsMissingOrBlankId() {
        for (body in listOf("""{"title":"x"}""", """{"id":null}""", """{"id":"   "}""")) {
            withStub(body = body) { stub ->
                val error = assertFailsWith<BridgeResponseException> {
                    HttpBridgeClient(stub.url).createSession("Treadmill question")
                }
                assertFalse(error.message.isNullOrBlank())
            }
        }
    }

    @Test
    fun sessionsWithMessagesUsesOneAggregateRequestAndParsesPreviews() = withStub(
        body = """{"sessions":[
            {"id":"ses_one","title":"One","kind":"work","messages":[
                {"role":"user","text":"hello","time":10},
                {"role":"assistant","text":"hi","time":20}
            ]},
            {"id":"ses_two","title":"Two","messages":[]}
        ]}""",
    ) { stub ->
        val sessions = HttpBridgeClient(stub.url).sessionsWithMessages(limit = 10, historyLimit = 5)

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions", request.path)
        assertEquals("limit=10&history=5", request.query)
        assertEquals(listOf("ses_one", "ses_two"), sessions.map { it.id })
        assertEquals(listOf("hello", "hi"), sessions[0].messages.map { it.text })
        assertEquals(20L, sessions[0].messages[1].time)
        assertTrue(sessions[1].messages.isEmpty())
    }

    @Test
    fun sessionsWithMessagesFallsBackToPerSessionHistoryForOldBridge() = withStub(
        routes = mapOf(
            "/sessions" to (200 to """{"sessions":[
                {"id":"ses_a","title":"A"},
                {"id":"ses_b","title":"B"}
            ]}"""),
            "/sessions/ses_a/history" to (200 to """{"messages":[
                {"role":"user","text":"hello","time":10}
            ]}"""),
            "/sessions/ses_b/history" to (502 to """{"error":"history failed"}"""),
        ),
    ) { stub ->
        val sessions = HttpBridgeClient(stub.url).sessionsWithMessages(limit = 10, historyLimit = 5)

        assertEquals(listOf("ses_a", "ses_b"), sessions.map { it.id })
        assertEquals(listOf("hello"), sessions[0].messages.map { it.text })
        assertEquals(10L, sessions[0].messages[0].time)
        assertTrue(sessions[1].messages.isEmpty())
        assertEquals(3, stub.requests.size)
        val listRequest = stub.requests[0]
        assertEquals("GET", listRequest.method)
        assertEquals("/sessions", listRequest.path)
        assertEquals("limit=10&history=5", listRequest.query)
        assertEquals(
            listOf("/sessions/ses_a/history", "/sessions/ses_b/history"),
            stub.requests.drop(1).map { it.path },
        )
        assertTrue(
            stub.requests.drop(1).all { it.method == "GET" && it.query == "limit=5" },
        )
    }

    @Test
    fun sessionsParsesTheOptionalSessionPage() = withStub(
        body = """{"sessions":[
            {"id":"ses_page","title":"Plan","kind":"work","page":"https://example.test/page"},
            {"id":"ses_plain","title":"Plain"}
        ]}""",
    ) { stub ->
        val sessions = HttpBridgeClient(stub.url).sessions()

        assertEquals("https://example.test/page", sessions[0].page)
        assertEquals(SessionKind.WORK, sessions[0].kind)
        assertEquals(null, sessions[1].page)
    }

    @Test
    fun sessionsParsesPagesAndUpdated() = withStub(
        body = """{"sessions":[
            {"id":"ses_pages","title":"Plan","updated":1700,
             "pages":[
                {"url":"https://example.test/page/one","title":"One","updated":1600},
                {"url":"https://example.test/page/two","title":"Two","updated":1700}
             ]}
        ]}""",
    ) { stub ->
        val session = HttpBridgeClient(stub.url).sessions().single()

        assertEquals(1700L, session.updated)
        assertEquals(
            listOf(
                SessionPage("https://example.test/page/one", "One", 1600),
                SessionPage("https://example.test/page/two", "Two", 1700),
            ),
            session.pages,
        )
        assertEquals("https://example.test/page/two", session.page)
        assertTrue(session.hasLavishPage)
    }

    @Test
    fun sessionsParsesParentStatusAndRunningChildren() = withStub(
        body = """{"sessions":[
            {"id":"ses_child","title":"Child","kind":"factory","parent_id":"ses_parent",
             "agent":"factory","status":"running","children_running":2,"children_count":3},
            {"id":"ses_plain","title":"Plain"}
        ]}""",
    ) { stub ->
        val sessions = HttpBridgeClient(stub.url).sessions()

        assertEquals("ses_parent", sessions[0].parentId)
        assertEquals("factory", sessions[0].agent)
        assertEquals("running", sessions[0].status)
        assertEquals(2, sessions[0].childrenRunning)
        assertEquals(3, sessions[0].childrenCount)
        assertEquals(null, sessions[1].parentId)
        assertEquals("", sessions[1].status)
        assertEquals(0, sessions[1].childrenRunning)
        assertEquals(0, sessions[1].childrenCount)
    }

    @Test
    fun sessionDetailParsesSessionAndToolCalls() = withStub(
        routes = mapOf(
            "/sessions/ses_parent" to (200 to """{
                "id":"ses_parent","title":"Run","kind":"factory","updated":1700,
                "parent_id":null,"agent":"general","status":"running","children_running":1,
                "children_count":2,
                "tool_calls":[
                    {"id":"call_1","tool":"shell","command":"pytest -q",
                     "status":"running","output":"","time":1600}
                ]
            }"""),
        ),
    ) { stub ->
        val detail = HttpBridgeClient(stub.url).sessionDetail("ses_parent")!!

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_parent", request.path)
        assertEquals("ses_parent", detail.session.id)
        assertEquals("Run", detail.session.title)
        assertEquals(SessionKind.FACTORY, detail.session.kind)
        assertEquals(1700L, detail.session.updated)
        assertEquals("general", detail.session.agent)
        assertEquals("running", detail.session.status)
        assertEquals(1, detail.session.childrenRunning)
        assertEquals(2, detail.session.childrenCount)
        val call = detail.toolCalls.single()
        assertEquals(
            SessionToolCall("call_1", "shell", "pytest -q", "running", "", 1600),
            call,
        )
    }

    @Test
    fun sessionTreeParsesChildrenWithoutToolCalls() = withStub(
        routes = mapOf(
            "/sessions/ses_parent/tree" to (200 to """{
                "session":{"id":"ses_parent","title":"Run","kind":"factory","updated":1700,
                    "parent_id":null,"agent":"general","status":"running",
                    "children_running":1,"children_count":1},
                "children":[
                    {"id":"ses_child","title":"Build","kind":"factory","updated":1600,
                     "parent_id":"ses_parent","agent":"factory","status":"running",
                     "children_running":0,"children_count":0}
                ],
                "depth_limit":1
            }"""),
        ),
    ) { stub ->
        val tree = HttpBridgeClient(stub.url).sessionTree("ses_parent")!!

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_parent/tree", request.path)
        assertEquals("ses_parent", tree.session.id)
        assertEquals(1, tree.session.childrenCount)
        val child = tree.children.single()
        assertEquals("ses_child", child.id)
        assertEquals("ses_parent", child.parentId)
        assertEquals("factory", child.agent)
        assertEquals("running", child.status)
        assertEquals(1, tree.depthLimit)
        assertTrue(tree.toolCalls.isEmpty())
    }

    @Test
    fun sessionToolCallsParsesShellCalls() = withStub(
        routes = mapOf(
            "/sessions/ses_child/tools" to (200 to """{
                "tool_calls":[
                    {"id":"call_1","tool":"shell","command":"pytest -q",
                     "status":"running","output":"12 passed","time":1600}
                ]
            }"""),
        ),
    ) { stub ->
        val calls = HttpBridgeClient(stub.url).sessionToolCalls("ses_child")!!

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_child/tools", request.path)
        assertEquals(
            SessionToolCall("call_1", "shell", "pytest -q", "running", "12 passed", 1600),
            calls.single(),
        )
    }

    @Test
    fun sessionsKeepsBlankTitleEmpty() = withStub(
        body = """{"sessions":[
            {"id":"ses_blank","title":""},
            {"id":"ses_missing"}
        ]}""",
    ) { stub ->
        val sessions = HttpBridgeClient(stub.url).sessions()

        assertEquals("", sessions[0].title)
        assertEquals("", sessions[1].title)
    }

    @Test
    fun invalidJsonMapsToBridgeResponseInsteadOfUnreachable() {
        withStub(body = "{not json") { stub ->
            val client = HttpBridgeClient(stub.url)
            val errors = listOf(
                assertFailsWith<BridgeResponseException> { client.sessions() },
                assertFailsWith<BridgeResponseException> { client.history("ses_one") },
                assertFailsWith<BridgeResponseException> { client.say("ses_one", "hi") },
                assertFailsWith<BridgeResponseException> { client.card("ses_one") },
                assertFailsWith<BridgeResponseException> {
                    client.decision("ses_one", "q1", "a", false)
                },
            )
            for (error in errors) {
                assertEquals(200, error.status)
                assertFalse(error.isBridgeUnreachable())
            }
        }
    }

    @Test
    fun historyParsesActivityWithoutReasoningOrToolOutput() = withStub(
        body = """{"messages":[{"role":"assistant","text":"Done","time":2,
            "activity":{"tool":"read","label":"Read","status":"completed",
            "input":"bridge.py","reasoning":"secret thinking","output":"secret output"}}]}""",
    ) { stub ->
        val messages = HttpBridgeClient(stub.url).history("ses_one", limit = 5)

        assertEquals(
            listOf(
                Message(
                    "assistant",
                    "Done",
                    2,
                    activity = ToolActivity("read", "Read", "completed", "bridge.py"),
                ),
            ),
            messages,
        )
        assertFalse(messages.toString().contains("secret"))
    }

    @Test
    fun pendingTurnReportsActivityOnlyWhilePending() = withStub(
        body = """{"accepted":true,"pending":true,"turn":"t1","partial":"",
            "activity":{"tool":"shell","label":"Shell","status":"running",
            "input":"ls","output":"secret output"}}""",
    ) { stub ->
        val turn = HttpBridgeClient(stub.url).pendingTurn("ses_one")

        val expected: PendingTurn? = PendingTurn(
            ToolActivity("shell", "Shell", "running", "ls"),
        )
        assertEquals(expected, turn)
        assertFalse(turn.toString().contains("secret"))
        assertEquals("GET", stub.requests.single().method)
        assertEquals("/sessions/ses_one/turn", stub.requests.single().path)
    }

    @Test
    fun pendingTurnIgnoresDoneOrMissingTurns() {
        withStub(
            body = """{"accepted":true,"answer":"Done","time":2,
                "user":{"text":"hello","time":1}}""",
        ) { stub ->
            assertNull(HttpBridgeClient(stub.url).pendingTurn("ses_one"))
        }
        withStub(status = 404, body = """{"error":"no turn for session"}""") { stub ->
            assertNull(HttpBridgeClient(stub.url).pendingTurn("ses_one"))
        }
    }

    @Test
    fun inboxParsesItemsAndDefaultsAMissingDelivery() = withStub(
        body = """{"items":[
            {"id":"msg_1","text":"first","delivery":"steer"},
            {"id":"msg_2","text":"second"},
            {"id":"msg_3","text":"queued","delivery":""},
            {"text":"no id"},
            {"id":"  ","text":"blank id"}
        ]}""",
    ) { stub ->
        val items = HttpBridgeClient(stub.url).inbox("ses_one")

        assertEquals(
            listOf(
                PendingMessage("msg_1", "first", "steer"),
                PendingMessage("msg_2", "second", "steer"),
                PendingMessage("msg_3", "queued", "steer"),
            ),
            items,
        )
        assertEquals("GET", stub.requests.single().method)
        assertEquals("/sessions/ses_one/inbox", stub.requests.single().path)
    }

    @Test
    fun inboxReturnsEmptyOn404() = withStub(
        status = 404,
        body = """{"error":"unknown path"}""",
    ) { stub ->
        assertEquals(emptyList(), HttpBridgeClient(stub.url).inbox("ses_one"))
    }

    @Test
    fun cancelInboxDeletesTheItemPath() = withStub(
        routes = mapOf(
            "/sessions/ses_one/inbox/msg_1" to (200 to """{"cancelled":true}"""),
        ),
    ) { stub ->
        assertTrue(HttpBridgeClient(stub.url).cancelInbox("ses_one", "msg_1"))

        val request = stub.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("/sessions/ses_one/inbox/msg_1", request.path)
    }

    @Test
    fun cancelInboxReturnsFalseFor404() = withStub(
        status = 404,
        body = """{"error":"unknown inbox item"}""",
    ) { stub ->
        assertFalse(HttpBridgeClient(stub.url).cancelInbox("ses_one", "msg_gone"))
    }

    @Test
    fun historyParsesTheAssistantAgent() = withStub(
        body = """{"messages":[
            {"role":"user","text":"Hi","time":1},
            {"role":"assistant","text":"Hello","time":2,"agent":"factory"}
        ]}""",
    ) { stub ->
        val messages = HttpBridgeClient(stub.url).history("ses_one", limit = 5)

        assertEquals(null, messages[0].agent)
        assertEquals("factory", messages[1].agent)
    }

    @Test
    fun historyParsesTheLavishPageField() = withStub(
        body = """{"messages":[
            {"role":"user","text":"Show it","time":1},
            {"role":"assistant","text":"Review ready","time":2,
             "page":"https://opencode-server.tail310833.ts.net:4387/session/abc"}
        ]}""",
    ) { stub ->
        val messages = HttpBridgeClient(stub.url).history("ses_one", limit = 5)

        assertNull(messages[0].page)
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/abc",
            messages[1].page,
        )
    }

    @Test
    fun sayParsesLavishPageOnAnswerAndUser() = withStub(
        body = """{"accepted":true,"answer":"Review ready",
            "time":2,"page":"https://opencode-server.tail310833.ts.net:4387/session/abc",
            "user":{"text":"Show it","time":1,
            "page":"https://opencode-server.tail310833.ts.net:4387/session/abc"}}""",
    ) { stub ->
        val reply = HttpBridgeClient(stub.url).say("ses_one", "Show it")

        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/abc",
            reply.page,
        )
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/abc",
            reply.user.page,
        )
    }

    @Test
    fun deleteSessionCallsDeleteAndReturnsTrue() = withStub(
        body = """{"deleted":true}""",
    ) { stub ->
        val deleted = HttpBridgeClient(stub.url).deleteSession("ses_one")

        assertTrue(deleted)
        val request = stub.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("/sessions/ses_one", request.path)
    }

    @Test
    fun deleteSessionReturnsFalseFor404() = withStub(
        status = 404,
        body = """{"deleted":false}""",
    ) { stub ->
        val deleted = HttpBridgeClient(stub.url).deleteSession("ses_gone")

        assertFalse(deleted)
        assertEquals("DELETE", stub.requests.single().method)
    }

    @Test
    fun setChannelPostsChannelToSession() = withStub(
        body = """{"channel":"notebook"}""",
    ) { stub ->
        HttpBridgeClient(stub.url).setChannel("ses_one", "notebook")

        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions/ses_one/channel", request.path)
        assertEquals("notebook", JSONObject(request.body).getString("channel"))
    }

    @Test
    fun deleteSessionMapsNon2xxErrorText() = withStub(
        status = 502,
        body = """{"error":"opencode unavailable"}""",
    ) { stub ->
        val error = assertFailsWith<BridgeResponseException> {
            HttpBridgeClient(stub.url).deleteSession("ses_one")
        }

        assertEquals(502, error.status)
        assertEquals("opencode unavailable", error.message)
    }

    @Test
    fun sayPollsPendingTurnWithPartialTextUntilAnswer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = mutableListOf<String>()
        var polls = 0
        server.createContext("/") { exchange ->
            exchange.requestBody.bufferedReader().use { it.readText() }
            seen += "${exchange.requestMethod} ${exchange.requestURI}"
            val (status, body) = when {
                exchange.requestMethod == "POST" -> 202 to """{"accepted":true,"pending":true,
                    "turn":"t1","partial":"","user_id":"msg_u2",
                    "user":{"text":"hello","time":1}}"""
                ++polls == 1 -> 202 to """{"accepted":true,"pending":true,"turn":"t1",
                    "partial":"Long ",
                    "user":{"text":"hello","time":1}}"""
                else -> 200 to """{"accepted":true,"answer":"Long done","time":3,
                    "user":{"text":"hello","time":1}}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val partials = mutableListOf<String>()
            val accepted = mutableListOf<Message>()
            val reply = HttpBridgeClient("http://127.0.0.1:${server.address.port}")
                .say("ses_one", "hello", { partials += it }, { }, { accepted += it })

            assertEquals(listOf("Long "), partials)
            assertEquals(listOf("hello"), accepted.map { it.text })
            assertEquals(listOf(1L), accepted.map { it.time })
            assertEquals("Long done", reply.answer)
            assertEquals(3L, reply.time)
            assertEquals("hello", reply.user.text)
            assertEquals(1L, reply.user.time)
            assertEquals("msg_u2", reply.inboxId)
            assertEquals("POST /sessions/ses_one/say", seen[0])
            assertEquals("GET /sessions/ses_one/turn?turn=t1", seen[1])
            assertEquals("GET /sessions/ses_one/turn?turn=t1", seen[2])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun sayAudioPostsPcmToAudioEndpointAndParsesReply() = withStub(
        body = """{"accepted":true,"answer":"Done","time":5,
            "user":{"text":"voice message","time":4}}""",
    ) { stub ->
        val pcm = byteArrayOf(1, 2, 3, 4)

        val reply = HttpBridgeClient(stub.url).sayAudio("ses_one", pcm)

        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions/ses_one/audio", request.path)
        assertEquals("audio/l16;rate=16000;channels=1", request.contentType)
        assertContentEquals(pcm, request.bodyBytes)
        assertEquals("Done", reply.answer)
        assertEquals("voice message", reply.user.text)
        assertEquals(5L, reply.time)
    }

    @Test
    fun sayAudioPollsPendingTurnUntilAnswer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = mutableListOf<String>()
        val contentTypes = mutableListOf<String>()
        var polls = 0
        server.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            seen += "${exchange.requestMethod} ${exchange.requestURI}"
            if (exchange.requestMethod == "POST") {
                contentTypes += exchange.requestHeaders.getFirst("Content-Type").orEmpty()
            }
            val (status, body) = when {
                exchange.requestMethod == "POST" -> 202 to """{"accepted":true,"pending":true,
                    "turn":"t1","partial":"",
                    "user":{"text":"voice message","time":1}}"""
                ++polls == 1 -> 202 to """{"accepted":true,"pending":true,"turn":"t1",
                    "partial":"Half ",
                    "user":{"text":"voice message","time":1}}"""
                else -> 200 to """{"accepted":true,"answer":"Half done","time":3,
                    "user":{"text":"voice message","time":1}}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val partials = mutableListOf<String>()
            val reply = HttpBridgeClient("http://127.0.0.1:${server.address.port}")
                .sayAudio("ses_one", byteArrayOf(9, 8), { partials += it }, {})

            assertEquals(listOf("Half "), partials)
            assertEquals("Half done", reply.answer)
            assertEquals(
                listOf(
                    "POST /sessions/ses_one/audio",
                    "GET /sessions/ses_one/turn?turn=t1",
                    "GET /sessions/ses_one/turn?turn=t1",
                ),
                seen,
            )
            assertEquals(listOf("audio/l16;rate=16000;channels=1"), contentTypes)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun sayAudioMapsNon2xxErrorText() = withStub(
        status = 502,
        body = """{"accepted":false,"error":"transcription failed"}""",
    ) { stub ->
        val error = assertFailsWith<BridgeResponseException> {
            HttpBridgeClient(stub.url).sayAudio("ses_one", byteArrayOf(1, 2))
        }

        assertEquals(502, error.status)
        assertEquals("transcription failed", error.message)
    }

    @Test
    fun sayReportsPendingActivityUntilFinalAnswer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var polls = 0
        server.createContext("/") { exchange ->
            exchange.requestBody.bufferedReader().use { it.readText() }
            val (status, body) = when {
                exchange.requestMethod == "POST" -> 202 to """{"accepted":true,"pending":true,
                    "turn":"t1","partial":"",
                    "activity":{"tool":"shell","label":"Shell","status":"running",
                    "input":"pytest -q","output":"secret shell output"},
                    "user":{"text":"hello","time":1}}"""
                ++polls == 1 -> 202 to """{"accepted":true,"pending":true,"turn":"t1",
                    "partial":"Long ",
                    "activity":{"tool":"grep","status":"running","input":"activity",
                    "reasoning":"secret thinking"},
                    "user":{"text":"hello","time":1}}"""
                else -> 200 to """{"accepted":true,"answer":"Long done","time":3,
                    "user":{"text":"hello","time":1}}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val activities = mutableListOf<ToolActivity?>()
            val reply = HttpBridgeClient("http://127.0.0.1:${server.address.port}")
                .say("ses_one", "hello", { }, { activities += it })

            val expected: List<ToolActivity?> = listOf(
                ToolActivity("shell", "Shell", "running", "pytest -q"),
                ToolActivity("grep", "Search", "running", "activity"),
            )
            assertEquals(expected, activities)
            assertFalse(activities.toString().contains("secret"))
            assertEquals("Long done", reply.answer)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun sayPollRetriesTransientTransportFailures() {
        val server = ServerSocket(0)
        val seen = mutableListOf<String>()
        val responder = Thread {
            for (index in 0 until 4) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    val requestLine = reader.readLine() ?: return@use
                    seen += requestLine
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toInt()
                        }
                    }
                    repeat(contentLength) { reader.read() }
                    // Drop the first poll connection before sending any response. The JDK
                    // retries it once internally, so reset that retry too to surface the
                    // IOException to the client.
                    if (index == 1) return@use
                    if (index == 2) {
                        socket.setSoLinger(true, 0)
                        return@use
                    }
                    val (status, body) = if (index == 0) {
                        "202 Accepted" to """{"accepted":true,"pending":true,"turn":"t1",
                            "partial":"Hel",
                            "activity":{"tool":"shell","label":"Shell","status":"running",
                            "input":"ls"},
                            "user":{"text":"hello","time":1}}"""
                    } else {
                        "200 OK" to """{"accepted":true,"answer":"Resumed","time":5,
                            "user":{"text":"hello","time":1}}"""
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val output = socket.getOutputStream()
                    output.write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.UTF_8))
                    output.write(bytes)
                    output.flush()
                }
            }
        }
        responder.start()
        try {
            val partials = mutableListOf<String>()
            val activities = mutableListOf<ToolActivity?>()
            val reply = HttpBridgeClient("http://127.0.0.1:${server.localPort}")
                .say("ses_one", "hello", { partials += it }, { activities += it })

            assertEquals("Resumed", reply.answer)
            assertEquals(listOf("Hel", ""), partials)
            assertEquals(
                listOf(
                    ToolActivity("shell", "Shell", "running", "ls"),
                    null,
                ),
                activities,
            )
            assertEquals(
                listOf(
                    "POST /sessions/ses_one/say HTTP/1.1",
                    "GET /sessions/ses_one/turn?turn=t1 HTTP/1.1",
                    "GET /sessions/ses_one/turn?turn=t1 HTTP/1.1",
                    "GET /sessions/ses_one/turn?turn=t1 HTTP/1.1",
                ),
                seen,
            )
        } finally {
            server.close()
            responder.join(2_000)
        }
    }

    @Test
    fun sayPollEndsOnNon2xxResponse() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var gets = 0
        server.createContext("/") { exchange ->
            exchange.requestBody.bufferedReader().use { it.readText() }
            val (status, body) = if (exchange.requestMethod == "POST") {
                202 to """{"accepted":true,"pending":true,"turn":"t1",
                    "user":{"text":"hello","time":1}}"""
            } else {
                gets++
                502 to """{"accepted":false,"error":"turn failed"}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val error = assertFailsWith<BridgeResponseException> {
                HttpBridgeClient("http://127.0.0.1:${server.address.port}")
                    .say("ses_one", "hello")
            }

            assertEquals(502, error.status)
            assertEquals(1, gets)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun deleteSessionKeepsTransportFailuresAsIoException() {
        val socket = ServerSocket(0)
        val port = socket.localPort
        socket.close()

        assertFailsWith<IOException> {
            HttpBridgeClient("http://127.0.0.1:$port").deleteSession("ses_one")
        }
    }

    @Test
    fun createSessionKeepsTransportFailuresAsIoException() {
        val socket = ServerSocket(0)
        val port = socket.localPort
        socket.close()

        assertFailsWith<IOException> {
            HttpBridgeClient("http://127.0.0.1:$port").createSession("Treadmill question")
        }
    }
    @Test
    fun historyHashCallsTheDedicatedHashEndpoint() = withStub(
        body = """{"hash":"abc123"}""",
    ) { stub ->
        val hash = HttpBridgeClient(stub.url).historyHash("ses_one")

        assertEquals("abc123", hash)
        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_one/history/hash", request.path)
    }

    @Test
    fun historyUpdateSendsAfterHashAndParsesChangedTail() = withStub(
        body = """{"changed":true,"hash":"h2","reset":false,"messages":[
            {"role":"assistant","text":"New answer","time":20}
        ]}""",
    ) { stub ->
        val update = HttpBridgeClient(stub.url).historyUpdate("ses_one", "h1", limit = 100)

        assertEquals(HistoryUpdate(true, "h2", listOf(Message("assistant", "New answer", 20)), false), update)
        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_one/history", request.path)
        assertEquals("limit=100&after=h1", request.query)
    }

    @Test
    fun historyUpdateParsesUnchangedResponse() = withStub(
        body = """{"changed":false,"hash":"h1","messages":[]}""",
    ) { stub ->
        val update = HttpBridgeClient(stub.url).historyUpdate("ses_one", "h1", limit = 100)

        assertEquals(HistoryUpdate(false, "h1", emptyList(), false), update)
    }

    @Test
    fun historyUpdateReturnsNullForLegacyBridgeResponse() = withStub(
        body = """{"messages":[{"role":"user","text":"Hello","time":1}]}""",
    ) { stub ->
        assertNull(HttpBridgeClient(stub.url).historyUpdate("ses_one", "h1", limit = 100))
    }

    @Test
    fun historyUpdateWithoutCachedHashAsksTheBridgeForAResetWindow() = withStub(
        body = """{"changed":true,"hash":"h1","reset":true,"messages":[
            {"role":"user","text":"Hello","time":10}
        ]}""",
    ) { stub ->
        val update = HttpBridgeClient(stub.url).historyUpdate("ses_one", null, limit = 100)

        assertEquals(
            HistoryUpdate(true, "h1", listOf(Message("user", "Hello", 10)), true),
            update,
        )
        assertEquals("limit=100&after=", stub.requests.single().query)
    }

    @Test
    fun historyPageSendsTheEncodedBeforeCursorAndParsesNext() = withStub(
        body = """{"messages":[{"role":"user","text":"Older","time":10}],
            "next":"abc+def=","has_more":true}""",
    ) { stub ->
        val page = HttpBridgeClient(stub.url).historyPage("ses_one", "abc+def=", limit = 20)

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_one/history", request.path)
        assertEquals("limit=20&before=abc%2Bdef%3D", request.query)
        assertEquals(listOf(Message("user", "Older", 10)), page!!.messages)
        assertEquals("abc+def=", page.next)
        assertTrue(page.hasMore)
    }

    @Test
    fun historyPageStartsAtTheNewestPageAndParsesTheEnd() = withStub(
        body = """{"messages":[{"role":"user","text":"Hello","time":10}],
            "next":null,"has_more":false}""",
    ) { stub ->
        val page = HttpBridgeClient(stub.url).historyPage("ses_one", null, limit = 20)

        assertEquals("limit=20&before=", stub.requests.single().query)
        assertEquals(listOf(Message("user", "Hello", 10)), page!!.messages)
        assertNull(page.next)
        assertFalse(page.hasMore)
    }

    @Test
    fun historyPageReturnsNullForLegacyBridgeResponse() = withStub(
        body = """{"messages":[{"role":"user","text":"Hello","time":1}]}""",
    ) { stub ->
        assertNull(HttpBridgeClient(stub.url).historyPage("ses_one", null, limit = 20))
    }

    @Test
    fun modelsParsesEnabledModelsAndVariants() = withStub(
        body = """{"models":[
            {"id":"glm-5.3-fast","providerID":"opencode-go","name":"GLM-5.3 Fast",
             "variants":["low","high"],"enabled":true},
            {"id":"savant","providerID":"opencode-free","name":"","variants":[],
             "enabled":false}
        ]}""",
    ) { stub ->
        val models = HttpBridgeClient(stub.url).models()

        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/models", request.path)
        assertEquals(
            listOf(
                ModelInfo(
                    id = "glm-5.3-fast",
                    providerID = "opencode-go",
                    name = "GLM-5.3 Fast",
                    variants = listOf("low", "high"),
                    enabled = true,
                ),
                ModelInfo(
                    id = "savant",
                    providerID = "opencode-free",
                    name = "savant",
                    variants = emptyList(),
                    enabled = false,
                ),
            ),
            models,
        )
    }

    @Test
    fun sessionModelReadsTheFlatRef() = withStub(
        body = """{"id":"glm-5.3-fast","providerID":"opencode-go","variant":"high"}""",
    ) { stub ->
        val model = HttpBridgeClient(stub.url).sessionModel("ses_one")

        assertEquals(ModelRef("glm-5.3-fast", "opencode-go", "high"), model)
        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_one/model", request.path)
    }

    @Test
    fun switchModelPostsModelRefWithVariant() = withStub(
        body = """{"id":"glm-5.3-fast","providerID":"opencode-go","variant":"high"}""",
    ) { stub ->
        val model = HttpBridgeClient(stub.url).switchModel(
            "ses_one",
            ModelRef("glm-5.3-fast", "opencode-go", "high"),
        )

        assertEquals(ModelRef("glm-5.3-fast", "opencode-go", "high"), model)
        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions/ses_one/model", request.path)
        val ref = JSONObject(request.body).getJSONObject("model")
        assertEquals("glm-5.3-fast", ref.getString("id"))
        assertEquals("opencode-go", ref.getString("providerID"))
        assertEquals("high", ref.getString("variant"))
    }

    @Test
    fun switchModelOmitsDefaultVariant() = withStub(
        body = """{"id":"glm-5.3-fast","providerID":"opencode-go","variant":"default"}""",
    ) { stub ->
        val model = HttpBridgeClient(stub.url).switchModel(
            "ses_one",
            ModelRef("glm-5.3-fast", "opencode-go", "default"),
        )

        assertEquals("default", model.variant)
        val ref = JSONObject(stub.requests.single().body).getJSONObject("model")
        assertEquals(setOf("id", "providerID"), ref.keys().asSequence().toSet())
    }

    @Test
    fun switchModelMapsNon2xxErrorText() = withStub(
        status = 400,
        body = """{"error":"unknown model: opencode-go/nope"}""",
    ) { stub ->
        val error = assertFailsWith<BridgeResponseException> {
            HttpBridgeClient(stub.url).switchModel("ses_one", ModelRef("nope", "opencode-go"))
        }

        assertEquals(400, error.status)
        assertEquals("unknown model: opencode-go/nope", error.message)
    }

    @Test
    fun carPageParsesTheConservativeModelAndSendsTheUrl() = withStub(
        body = """
            {"url":"https://example.test:4387/session/abc","title":"Choose a plan",
             "blocks":[
               {"type":"text","id":"text-1","text":"Choose a plan","heading":1},
               {"type":"rows","id":"rows-1","label":"Notes","items":[
                 {"id":"row-1","title":"First","text":"Detail"}]},
               {"type":"radio","id":"plan","label":"Plan","options":[
                 {"id":"starter","label":"Starter","selected":true},
                 {"id":"pro","label":"Pro"}]},
               {"type":"buttons","items":[{"id":"go","label":"Send","enabled":false}]},
               {"type":"input","id":"note","label":"Note","value":"hi","multiline":true},
               {"type":"image","id":"img","url":"https://example.test/a.png","alt":"Diagram"}
             ],
             "rows":[
               {"title":"Choose a plan","text":"Pick one option below."},
               {"title":"Starter","text":"Selected","action":"select","element":"plan","option":"starter"},
               {"title":"Send","action":"button","element":"go","enabled":false},
               {"title":"Speak answer","text":"Note: hi","action":"speak","element":"note","mic":true}
             ],
             "fallback":"Not shown here: table.","phone_hint":"Full page on the phone"}
        """.trimIndent(),
    ) { stub ->
        val page = HttpBridgeClient(stub.url).carPage(
            "ses_x",
            "https://example.test:4387/session/abc",
        )

        val loaded = page!!
        assertEquals("Choose a plan", loaded.title)
        assertEquals(6, loaded.blocks.size)
        assertEquals("Detail", (loaded.blocks[1] as CarPageBlock.Rows).items.single().text)
        assertTrue((loaded.blocks[2] as CarPageBlock.Radio).options.first().selected)
        assertFalse((loaded.blocks[3] as CarPageBlock.Buttons).items.single().enabled)
        assertEquals("Note", loaded.inputs.single().label)
        assertTrue(loaded.inputs.single().multiline)
        assertEquals("Diagram", (loaded.blocks[5] as CarPageBlock.Image).alt)
        assertEquals("Full page on the phone", loaded.phoneHint)
        assertEquals(4, loaded.rows.size)
        assertEquals("Starter", loaded.rows[1].title)
        assertEquals("select", loaded.rows[1].action)
        assertEquals("plan", loaded.rows[1].element)
        assertEquals("starter", loaded.rows[1].option)
        assertFalse(loaded.rows[2].enabled)
        assertEquals("speak", loaded.rows[3].action)
        assertTrue(loaded.rows[3].mic)
        val request = stub.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/sessions/ses_x/car-page", request.path)
        assertTrue(request.query.contains("url="))
    }

    @Test
    fun interactCarPagePostsElementActionValueAndUrl() = withStub(
        body = """
            {"url":"https://example.test:4387/session/abc","title":"Choose a plan",
             "blocks":[{"type":"input","id":"note","label":"Note","value":"new"}],
             "phone_hint":"Full page on the phone"}
        """.trimIndent(),
    ) { stub ->
        val page = HttpBridgeClient(stub.url).interactCarPage(
            "ses_x",
            "note",
            "input",
            "new",
            "https://example.test:4387/session/abc",
            mapOf("note" to "new"),
            mapOf("plan" to "pro"),
        )

        assertEquals("new", page!!.inputs.single().value)
        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions/ses_x/page/interaction", request.path)
        val json = JSONObject(request.body)
        assertEquals("note", json.getString("element"))
        assertEquals("input", json.getString("action"))
        assertEquals("new", json.getString("value"))
        assertEquals("https://example.test:4387/session/abc", json.getString("url"))
        assertEquals("new", json.getJSONObject("inputs").getString("note"))
        assertEquals("pro", json.getJSONObject("radios").getString("plan"))
    }

    @Test
    fun refreshCarPagePostsLocalFormStateAndParsesDeliveredRows() = withStub(
        body = """
            {"url":"https://example.test:4387/session/abc","title":"Form",
             "blocks":[
               {"type":"input","id":"note","label":"Note","value":"new"},
               {"type":"radio","id":"plan","label":"Plan","options":[
                 {"id":"pro","label":"Pro","selected":true}]}
             ],
             "rows":[
               {"title":"Pro","text":"Selected","action":"select",
                "element":"plan","option":"pro"},
               {"title":"Speak answer","text":"Note: new","action":"speak",
                "element":"note","mic":true}
             ],
             "phone_hint":"Full page on the phone"}
        """.trimIndent(),
    ) { stub ->
        val page = HttpBridgeClient(stub.url).refreshCarPage(
            "ses_x",
            "https://example.test:4387/session/abc",
            mapOf("note" to "new"),
            mapOf("plan" to "pro"),
        )

        val loaded = page!!
        assertEquals("Note: new", loaded.rows[1].text)
        assertEquals("pro", loaded.rows[0].option)
        val request = stub.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/sessions/ses_x/car-page", request.path)
        val json = JSONObject(request.body)
        assertEquals("https://example.test:4387/session/abc", json.getString("url"))
        assertEquals("new", json.getJSONObject("inputs").getString("note"))
        assertEquals("pro", json.getJSONObject("radios").getString("plan"))
    }

    @Test
    fun sessionFixtureDecodesWithoutHttpServer() {
        val session = BridgeProtocolCodec.decodeSessions(
            bridgeFixture("session-with-pages.json"),
        ).single()

        assertEquals("ses_fixture", session.id)
        assertEquals("Plan review", session.title)
        assertEquals(SessionKind.WORK, session.kind)
        assertEquals(1700000003000L, session.updated)
        assertEquals(2, session.pages.size)
        assertEquals("work", session.agent)
        assertEquals(1, session.childrenRunning)
        assertEquals(2, session.childrenCount)
        assertEquals(
            listOf("Please open the review", "Review ready: https://opencode-server.tail310833.ts.net:4387/session/second"),
            session.messages.map { it.text },
        )
    }

    @Test
    fun messageAndHistoryFixturesDecodeWithoutHttpServer() {
        val messages = BridgeProtocolCodec.decodeMessages(
            bridgeFixture("messages.json").getJSONArray("messages"),
        )
        assertEquals(3, messages.size)
        assertEquals("Read", messages[1].activity?.label)
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/abc",
            messages[1].page,
        )

        val tail = BridgeProtocolCodec.decodeHistoryUpdateResponse(
            bridgeFixture("history-tail.json"),
        )!!
        assertEquals("hash-2", tail.hash)
        assertEquals(2, tail.messages.size)

        val reset = BridgeProtocolCodec.decodeHistoryUpdateResponse(
            bridgeFixture("history-reset.json"),
        )!!
        assertTrue(reset.reset)

        val older = BridgeProtocolCodec.decodeHistoryPageResponse(
            bridgeFixture("history-older.json"),
        )!!
        assertEquals("cursor+next=", older.next)
        assertTrue(older.hasMore)
    }

    @Test
    fun cardAndCarPageFixturesDecodeWithoutHttpServer() {
        val card = BridgeProtocolCodec.decodeDecisionCard(bridgeFixture("decision-card.json"))
        assertEquals("Choose a plan", card.title)
        assertEquals("starter", card.answers["q1"])
        assertEquals("pro", card.questions.single().recommended)

        val page = BridgeProtocolCodec.decodeCarPage(
            bridgeFixture("car-page.json").getJSONObject("page"),
        )
        assertEquals("Choose a plan", page.title)
        assertEquals(8, page.blocks.size)
        assertEquals("Send answer", (page.blocks[6] as CarPageBlock.Buttons).items.single().label)
    }

    @Test
    fun modelTurnReplyAndModelRecentsFixturesDecodeWithoutHttpServer() {
        val models = BridgeProtocolCodec.decodeModels(bridgeFixture("models.json"))
        assertEquals(listOf("glm-5.3-fast", "savant"), models.map { it.id })
        assertEquals("savant", models[1].name)

        val turn = BridgeProtocolCodec.decodePendingTurn(bridgeFixture("pending-turn.json"))
        assertEquals("Shell", turn?.activity?.label)

        val reply = BridgeProtocolCodec.decodeReply(bridgeFixture("reply.json"), "fallback")
        assertEquals("Review ready: https://opencode-server.tail310833.ts.net:4387/session/abc", reply.answer)
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/abc",
            reply.user.page,
        )

        val recents = BridgeProtocolCodec.decodeModelRecents(
            JSONObject("""{"models":[{"id":"glm-5.3-fast","providerID":"opencode-go","variant":"high"}]}"""),
        )
        assertEquals(listOf(ModelRef("glm-5.3-fast", "opencode-go", "high")), recents)
    }

}
