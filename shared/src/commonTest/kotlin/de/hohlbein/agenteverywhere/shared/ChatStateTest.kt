package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

private class ChatFakeBridgeClient(
    var historyResult: () -> List<Message> = { emptyList() },
    var sayResult: (String) -> Reply = { Reply("Answer", Message("user", it, 2), 3) },
) : BridgeClient {
    val said = mutableListOf<String>()
    var onSay: () -> Unit = {}
    var onProgress: ((String, (String) -> Unit) -> Reply)? = null

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    var lastHistoryLimit: Int? = null

    override fun history(sessionId: String, limit: Int): List<Message> {
        lastHistoryLimit = limit
        return historyResult()
    }

    override fun say(sessionId: String, text: String): Reply = say(sessionId, text) {}

    override fun say(sessionId: String, text: String, onPartial: (String) -> Unit): Reply {
        said += text
        onSay()
        return onProgress?.invoke(text, onPartial) ?: sayResult(text)
    }

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean = true
}

class ChatStateTest {
    @Test
    fun loadsHistory() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val state = ChatState(client, "ses_one")
        assertTrue(state.loading)

        state.load()

        assertFalse(state.loading)
        assertEquals(listOf("Hello"), state.messages!!.map { it.text })
        assertNull(state.error)
        assertFalse(state.unreachable)
        assertTrue(state.loaded)
    }

    @Test
    fun loadErrorIsShown() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")

        state.load()

        assertFalse(state.loading)
        assertEquals("Bridge down", state.error)
        assertEquals(emptyList<Message>(), state.messages)
        assertTrue(state.unreachable)
        assertFalse(state.loaded)
    }

    @Test
    fun loadHttpErrorKeepsBridgeReachable() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { throw BridgeResponseException(502, "model unavailable") },
        )
        val state = ChatState(client, "ses_one")

        state.load()

        assertEquals("model unavailable", state.error)
        assertFalse(state.unreachable)
        assertFalse(state.loaded)
    }

    @Test
    fun sendWaitsInvalidatesAndAppendsAnswer() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val changed = mutableListOf<Boolean>()
        var waitingDuringSay = false
        var secondReply: Boolean? = null
        client.onSay = {
            waitingDuringSay = state.waiting
            secondReply = runBlocking { state.send("second") }
        }

        val handled = state.send("  Any failures? ") { changed += state.waiting }

        assertTrue(handled)
        assertEquals(listOf(true, false), changed)
        assertTrue(waitingDuringSay)
        assertEquals(listOf("  Any failures? "), client.said)
        assertFalse(secondReply!!)
        assertFalse(state.waiting)
        assertNull(state.error)
        assertEquals(
            listOf("user", "user", "assistant"),
            state.messages!!.map { it.role },
        )
        assertEquals("Answer", state.messages!!.last().text)
        assertEquals(3L, state.messages!!.last().time)
    }

    @Test
    fun sendIsIgnoredBeforeHistoryLoad() = runBlocking {
        val client = ChatFakeBridgeClient()
        val state = ChatState(client, "ses_one")

        assertFalse(state.send("Hello"))

        assertTrue(client.said.isEmpty())
        assertFalse(state.waiting)
        assertNull(state.error)
    }

    @Test
    fun blankSendIsIgnored() = runBlocking {
        val client = ChatFakeBridgeClient()
        val state = ChatState(client, "ses_one")
        state.load()

        assertFalse(state.send("   "))

        assertTrue(client.said.isEmpty())
        assertFalse(state.waiting)
        assertNull(state.error)
    }

    @Test
    fun loadsRequestedHistoryLimit() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val state = ChatState(client, "ses_one")

        state.load()

        assertEquals(10, client.lastHistoryLimit)
        assertEquals(10, CHAT_TURNS)
    }

    @Test
    fun loadDropsBlankMessagesBeforeKeepingTheLatestTen() = runBlocking {
        val history = (1..15).map { index ->
            if (index % 3 == 0) {
                Message("assistant", if (index % 2 == 0) "  " else "", index.toLong())
            } else {
                Message(if (index % 2 == 0) "assistant" else "user", "message $index", index.toLong())
            }
        }
        val client = ChatFakeBridgeClient(historyResult = { history })
        val state = ChatState(client, "ses_one")

        state.load()

        assertEquals(
            listOf(1, 2, 4, 5, 7, 8, 10, 11, 13, 14).map { "message $it" },
            state.messages!!.map { it.text },
        )
    }

    @Test
    fun keepsOnlyTheLatestTenMessages() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = {
                val turn = it.removePrefix("msg")
                Reply("Answer $turn", Message("user", it, 10L), 20L)
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        repeat(5) { state.send("msg$it") }

        assertEquals(10, state.messages!!.size)
        assertEquals(
            listOf(
                "msg0", "Answer 0", "msg1", "Answer 1", "msg2",
                "Answer 2", "msg3", "Answer 3", "msg4", "Answer 4",
            ),
            state.messages!!.map { it.text },
        )
        assertEquals(
            listOf(10L, 20L, 10L, 20L, 10L, 20L, 10L, 20L, 10L, 20L),
            state.messages!!.map { it.time },
        )
    }

    @Test
    fun sendShowsGrowingPartialAnswerAndReplacesItWithFinal() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onProgress = { text, onPartial ->
            onPartial("First")
            onPartial("First second")
            Reply("First second final", Message("user", text, 10L), 20L)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        val previews = mutableListOf<List<Message>>()
        val answered = state.send("Question") {
            if (state.partialAnswer.isNotEmpty()) previews += phoneChatUi(state, "").messages
        }

        assertTrue(answered)
        assertEquals(
            listOf("First", "First second"),
            previews.map { it.last().text },
        )
        assertTrue(previews.all { it.dropLast(1).map { message -> message.text } == listOf("Hello") })
        assertTrue(previews.all { it.last().role == "assistant" && it.last().time == 0L })
        assertFalse(state.waiting)
        assertEquals("", state.partialAnswer)
        assertEquals(listOf("Hello", "Question", "First second final"), phoneChatUi(state, "").messages.map { it.text })
        assertEquals(listOf("user", "user", "assistant"), state.messages!!.map { it.role })
        assertEquals("First second final", state.messages!!.last().text)
        assertEquals(20L, state.messages!!.last().time)
    }

    @Test
    fun failedSendClearsThePartialPreview() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onProgress = { _, onPartial ->
            onPartial("Half answer")
            throw BridgeResponseException(502, "turn failed")
        }
        val state = ChatState(client, "ses_one")
        state.load()
        var previewSeen = false
        val answered = state.send("Question") {
            if (state.partialAnswer == "Half answer") previewSeen = true
        }

        assertTrue(answered)
        assertTrue(previewSeen)
        assertEquals("", state.partialAnswer)
        assertFalse(state.waiting)
        assertEquals("turn failed", state.error)
        assertFalse(state.unreachable)
        assertEquals(listOf("Hello"), phoneChatUi(state, "").messages.map { it.text })
    }

    @Test
    fun sendErrorClearsWaitingAndKeepsTurns() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val changed = mutableListOf<Boolean>()
        state.send("Are you there?") { changed += state.waiting }

        assertEquals(listOf(true, false), changed)
        assertFalse(state.waiting)
        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertEquals(listOf("Hello"), state.messages!!.map { it.text })
    }

    @Test
    fun reloadAfterFailedSendClearsStaleUnreachable() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        state.send("Are you there?")
        assertTrue(state.loaded)
        assertTrue(state.unreachable)

        assertTrue(shouldReloadOnVpnReconnect(true, state.loaded, state.unreachable))
        state.load()

        assertFalse(state.unreachable)
        assertTrue(state.loaded)
        assertEquals(listOf("Hello"), state.messages!!.map { it.text })
    }

    @Test
    fun retryLoadShowsCheckingAndClearsStaleUnreachable() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        state.send("Are you there?")
        assertTrue(state.unreachable)

        state.beginLoad()

        assertFalse(state.unreachable)
        assertTrue(state.reloading)
        assertTrue(state.loading)
        assertEquals(
            BridgeStatus.CHECKING,
            bridgeStatus(checking = state.reloading || state.messages == null, unreachable = state.unreachable),
        )

        state.load()

        assertFalse(state.reloading)
        assertFalse(state.unreachable)
    }

    @Test
    fun sendHttpErrorDoesNotMarkBridgeOffline() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw BridgeResponseException(502, "model unavailable") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Are you there?")

        assertEquals("model unavailable", state.error)
        assertFalse(state.unreachable)
    }
}
