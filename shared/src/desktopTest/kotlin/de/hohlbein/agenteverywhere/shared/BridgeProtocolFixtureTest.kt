package de.hohlbein.agenteverywhere.shared

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

private fun fixturesDir(): File {
    var dir: File? = File(System.getProperty("user.dir")).absoluteFile
    while (dir != null) {
        val candidate = File(dir, "fixtures/bridge")
        if (File(dir, "settings.gradle.kts").isFile && candidate.isDirectory) return candidate
        dir = dir.parentFile
    }
    error("fixtures/bridge not found from ${System.getProperty("user.dir")}")
}

private fun fixture(name: String): JSONObject =
    JSONObject(File(fixturesDir(), name).readText(Charsets.UTF_8))

class BridgeProtocolFixtureTest {
    @Test
    fun lavishUrlFixturesMatchProtocol() {
        val fixture = fixture("lavish-urls.json")

        val cases = fixture.getJSONArray("cases")
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val text = case.getString("text")
            val urls = case.getJSONArray("urls")
            val expected = (0 until urls.length()).map { urls.getString(it) }
            assertEquals(expected, BridgeProtocol.extractLavishUrls(text), text)
            assertEquals(expected.lastOrNull(), BridgeProtocol.messagePage(text), text)
        }

        val valid = fixture.getJSONArray("valid")
        for (index in 0 until valid.length()) {
            val url = valid.getString(index)
            assertTrue(BridgeProtocol.isLavishUrl(url), url)
        }
        val invalid = fixture.getJSONArray("invalid")
        for (index in 0 until invalid.length()) {
            val url = invalid.getString(index)
            assertFalse(BridgeProtocol.isLavishUrl(url), url)
        }
    }

    @Test
    fun sessionWithPagesDecodesAndRoundTrips() {
        val raw = fixture("session-with-pages.json")
        val session = BridgeProtocolCodec.decodeSessions(raw).single()

        assertEquals("ses_fixture", session.id)
        assertEquals("Plan review", session.title)
        assertEquals(SessionKind.WORK, session.kind)
        assertEquals(1700000003000L, session.updated)
        assertEquals("https://opencode-server.tail310833.ts.net:4387/session/second", session.page)
        assertEquals(
            listOf(
                SessionPage(
                    "https://opencode-server.tail310833.ts.net:4387/session/first",
                    "First review",
                    1700000001000L,
                ),
                SessionPage(
                    "https://opencode-server.tail310833.ts.net:4387/session/second",
                    "Second review",
                    1700000002000L,
                ),
            ),
            session.pages,
        )
        assertEquals("work", session.agent)
        assertEquals("done", session.status)
        assertEquals(1, session.childrenRunning)
        assertEquals(2, session.childrenCount)
        assertEquals("phone", session.channel)
        assertNull(session.parentId)
        assertEquals(2, session.messages.size)
        assertNull(session.messages[0].page)
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/second",
            session.messages[1].page,
        )
        val encoded = BridgeProtocolCodec.encodeSession(session)
        assertEquals(session, BridgeProtocolCodec.decodeSession(encoded))
        val rawSession = raw.getJSONArray("sessions").getJSONObject(0)
        assertEquals(rawSession.getString("channel"), encoded.getString("channel"))
        assertEquals(rawSession.getString("status"), encoded.getString("status"))
        assertEquals(rawSession.getInt("children_running"), encoded.getInt("children_running"))
        assertEquals(rawSession.getInt("children_count"), encoded.getInt("children_count"))
    }

    @Test
    fun messagesWithAndWithoutLavishUrlDecodeAndRoundTrip() {
        val messages = BridgeProtocolCodec.decodeMessages(
            fixture("messages.json").getJSONArray("messages"),
        )

        assertEquals(3, messages.size)
        assertNull(messages[0].page)
        assertEquals("https://opencode-server.tail310833.ts.net:4387/session/abc", messages[1].page)
        assertEquals("work", messages[1].agent)
        assertEquals(
            ToolActivity("read", "Read", "completed", "docs/architecture.md"),
            messages[1].activity,
        )
        assertNull(messages[2].page)
        assertNull(messages[2].activity)
        assertEquals(
            messages,
            BridgeProtocolCodec.decodeMessages(BridgeProtocolCodec.encodeMessages(messages)),
        )
    }

    @Test
    fun messageIdsRoundTripThroughCodec() {
        val message = Message("user", "Hello", 1000, id = "msg_1")
        assertEquals(
            message,
            BridgeProtocolCodec.decodeMessage(BridgeProtocolCodec.encodeMessage(message)),
        )
        val reply = Reply("Answer", message, 2000)
        assertEquals(reply, BridgeProtocolCodec.decodeReply(BridgeProtocolCodec.encodeReply(reply)))
    }

    @Test
    fun historyFixturesDecodeAndRoundTrip() {
        val tail = BridgeProtocolCodec.decodeHistoryUpdate(fixture("history-tail.json"))
        assertTrue(tail.changed)
        assertEquals("hash-2", tail.hash)
        assertFalse(tail.reset)
        assertEquals(2, tail.messages.size)
        assertEquals(
            ToolActivity("shell", "Shell", "completed", "pytest -q"),
            tail.messages[1].activity,
        )
        assertEquals(
            tail,
            BridgeProtocolCodec.decodeHistoryUpdate(BridgeProtocolCodec.encodeHistoryUpdate(tail)),
        )

        val reset = BridgeProtocolCodec.decodeHistoryUpdate(fixture("history-reset.json"))
        assertTrue(reset.changed)
        assertTrue(reset.reset)
        assertEquals("hash-reset", reset.hash)
        assertEquals(
            "https://opencode-server.tail310833.ts.net:4387/session/recent",
            reset.messages[0].page,
        )
        assertEquals(
            reset,
            BridgeProtocolCodec.decodeHistoryUpdate(BridgeProtocolCodec.encodeHistoryUpdate(reset)),
        )

        val older = BridgeProtocolCodec.decodeHistoryPage(fixture("history-older.json"))
        assertEquals("cursor+next=", older.next)
        assertTrue(older.hasMore)
        assertEquals(2, older.messages.size)
        assertEquals(
            older,
            BridgeProtocolCodec.decodeHistoryPage(BridgeProtocolCodec.encodeHistoryPage(older)),
        )
    }

    @Test
    fun replyFixtureDecodesAndRoundTrips() {
        val raw = fixture("reply.json")
        val reply = BridgeProtocolCodec.decodeReply(raw)

        assertEquals(true, reply.accepted)
        assertEquals("Review ready: https://opencode-server.tail310833.ts.net:4387/session/abc", reply.answer)
        assertEquals(3000L, reply.time)
        assertEquals("https://opencode-server.tail310833.ts.net:4387/session/abc", reply.page)
        assertEquals("Show the review at https://opencode-server.tail310833.ts.net:4387/session/abc", reply.user.text)
        assertEquals(1000L, reply.user.time)
        assertEquals("https://opencode-server.tail310833.ts.net:4387/session/abc", reply.user.page)

        val encoded = BridgeProtocolCodec.encodeReply(reply)
        assertEquals(reply, BridgeProtocolCodec.decodeReply(encoded))
        assertEquals(raw.getBoolean("accepted"), encoded.getBoolean("accepted"))
        assertEquals(raw.getString("page"), encoded.getString("page"))
        assertEquals(raw.getJSONObject("user").getString("page"), encoded.getJSONObject("user").getString("page"))
    }

    @Test
    fun decisionCardFixtureDecodesAndRoundTrips() {
        val card = BridgeProtocolCodec.decodeDecisionCard(fixture("decision-card.json"))

        assertEquals("Choose a plan", card.title)
        assertEquals("One answer per question", card.subtitle)
        val question = card.questions.single()
        assertEquals("q1", question.id)
        assertEquals("Which plan?", question.label)
        assertEquals("pro", question.recommended)
        assertEquals(
            listOf(
                DecisionOption("starter", "Starter", "free"),
                DecisionOption("pro", "Pro"),
            ),
            question.options,
        )
        assertEquals("starter", card.answers["q1"])
        assertFalse(card.closed)
        assertEquals(
            card,
            BridgeProtocolCodec.decodeDecisionCard(BridgeProtocolCodec.encodeDecisionCard(card)),
        )
    }

    @Test
    fun carPageFixtureDecodesAndRoundTrips() {
        val rawPage = fixture("car-page.json").getJSONObject("page")
        val page = BridgeProtocolCodec.decodeCarPage(rawPage)

        assertEquals("https://example.test:4387/session/abc", page.url)
        assertEquals("Choose a plan", page.title)
        assertEquals(8, page.blocks.size)
        val heading = page.blocks[1] as CarPageBlock.Text
        assertEquals("Choose a plan", heading.text)
        assertEquals(1, heading.heading)
        val radio = page.blocks[4] as CarPageBlock.Radio
        assertEquals("plan", radio.id)
        assertEquals("Plan", radio.label)
        assertEquals("Plan", radio.context)
        assertEquals(listOf("starter", "pro"), radio.options.map { it.id })
        assertTrue(radio.options.first().selected)
        assertEquals("""input[name="plan"][type="radio"][value="starter"]""", radio.options.first().selector)
        val input = page.inputs.single()
        assertEquals("note", input.id)
        assertEquals("hello", input.value)
        assertTrue(input.multiline)
        assertEquals("Choose a plan", input.context)
        assertEquals("""textarea[name="note"]""", input.selector)
        val buttons = page.blocks[6] as CarPageBlock.Buttons
        val go = buttons.items.single()
        assertEquals("go", go.id)
        assertTrue(go.enabled)
        assertEquals("Choose a plan", go.context)
        assertEquals("#go", go.selector)
        val rows = page.blocks[7] as CarPageBlock.Rows
        assertEquals(listOf("First item", "Second item"), rows.items.map { it.title })
        val image = page.blocks[0] as CarPageBlock.Image
        assertEquals("https://example.test/diagram.png", image.url)
        assertEquals("Diagram", image.alt)
        assertEquals("Full page on the phone", page.phoneHint)
        assertEquals("Diagram", page.rows[0].title)
        assertEquals("https://example.test/diagram.png", page.rows[0].imageUrl)

        val encoded = BridgeProtocolCodec.encodeCarPage(page)
        assertEquals(page, BridgeProtocolCodec.decodeCarPage(encoded))

        val rawRadio = rawPage.getJSONArray("blocks").getJSONObject(4)
        val encodedRadio = encoded.getJSONArray("blocks").getJSONObject(4)
        assertEquals(rawRadio.getString("context"), encodedRadio.getString("context"))
        assertEquals(
            rawRadio.getJSONArray("options").getJSONObject(0).getString("selector"),
            encodedRadio.getJSONArray("options").getJSONObject(0).getString("selector"),
        )
        val rawInput = rawPage.getJSONArray("blocks").getJSONObject(5)
        val encodedInput = encoded.getJSONArray("blocks").getJSONObject(5)
        assertEquals(rawInput.getString("context"), encodedInput.getString("context"))
        assertEquals(rawInput.getString("selector"), encodedInput.getString("selector"))
        val rawButton = rawPage.getJSONArray("blocks").getJSONObject(6)
            .getJSONArray("items").getJSONObject(0)
        val encodedButton = encoded.getJSONArray("blocks").getJSONObject(6)
            .getJSONArray("items").getJSONObject(0)
        assertEquals(rawButton.getString("context"), encodedButton.getString("context"))
        assertEquals(rawButton.getString("selector"), encodedButton.getString("selector"))
    }

    @Test
    fun modelsFixtureDecodesAndRoundTrips() {
        val models = BridgeProtocolCodec.decodeModels(fixture("models.json"))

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
        assertEquals(
            models,
            BridgeProtocolCodec.decodeModels(BridgeProtocolCodec.encodeModels(models)),
        )
    }

    @Test
    fun pendingTurnAndReplyFixturesDecodeAndRoundTrip() {
        val pending = BridgeProtocolCodec.decodePendingTurn(fixture("pending-turn.json"))
        assertEquals(
            PendingTurn(ToolActivity("shell", "Shell", "running", "pytest -q")),
            pending,
        )
        assertEquals(
            pending,
            BridgeProtocolCodec.decodePendingTurn(
                BridgeProtocolCodec.encodePendingTurn(pending!!),
            ),
        )
        assertNull(BridgeProtocolCodec.decodePendingTurn(JSONObject("""{"pending":false}""")))

        val url = "https://opencode-server.tail310833.ts.net:4387/session/abc"
        val reply = BridgeProtocolCodec.decodeReply(fixture("reply.json"))
        assertEquals("Review ready: $url", reply.answer)
        assertEquals(3000L, reply.time)
        assertEquals(url, reply.page)
        assertEquals("user", reply.user.role)
        assertEquals("Show the review at $url", reply.user.text)
        assertEquals(1000L, reply.user.time)
        assertEquals(url, reply.user.page)
        assertEquals(
            reply,
            BridgeProtocolCodec.decodeReply(BridgeProtocolCodec.encodeReply(reply)),
        )
    }
}
