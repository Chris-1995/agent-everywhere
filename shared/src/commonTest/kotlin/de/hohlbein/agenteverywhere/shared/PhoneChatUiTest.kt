package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

private class PhoneChatFakeClient(
    var historyResult: () -> List<Message> = { emptyList() },
    var sayResult: (String) -> Reply = { Reply("Answer", Message("user", it, 2), 3) },
) : ChatApi {
    var onSay: () -> Unit = {}

    override fun history(sessionId: String, limit: Int): List<Message> = historyResult()

    override fun historyHash(sessionId: String): String? = null

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? = null

    override fun historyPage(sessionId: String, before: String?, limit: Int): HistoryPage? = null

    override fun pendingTurn(sessionId: String): PendingTurn? = null

    override fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply {
        onSay()
        return sayResult(text)
    }

    override fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = error("unused")
}

class PhoneChatUiTest {
    @Test
    fun mapsAllMessagesOldestFirstAndDropsBlanks() = runBlocking {
        val history = (1..14).map { index ->
            when (index) {
                5, 10 -> Message("assistant", "   ", index.toLong())
                else -> Message(
                    if (index % 2 == 0) "assistant" else "user",
                    "message $index",
                    index.toLong(),
                )
            }
        }
        val client = PhoneChatFakeClient(historyResult = { history })
        val state = ChatState(client, "ses_one")

        assertTrue(phoneChatUi(state, "").loading)

        state.load()
        val ui = phoneChatUi(state, "")

        assertFalse(ui.loading)
        val expected = listOf(1, 2, 3, 4, 6, 7, 8, 9, 11, 12, 13, 14)
        assertEquals(expected.map { "message $it" }, ui.messages.map { it.text })
        assertEquals(expected.map { it.toLong() }, ui.messages.map { it.time })
        assertFalse(ui.waiting)
        assertNull(ui.error)
        assertFalse(ui.bridgeOffline)
    }

    @Test
    fun chatMessagesKeepMarkdownForTheRenderer() = runBlocking {
        val client = PhoneChatFakeClient(
            historyResult = {
                listOf(
                    Message("user", "Is `main` green?", 1),
                    Message(
                        "assistant",
                        "Yes, see [PR #65](https://example.test/pull/65) and `build.gradle.kts`.",
                        2,
                    ),
                )
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val ui = phoneChatUi(state, "")

        assertEquals(
            listOf(
                "Is `main` green?",
                "Yes, see [PR #65](https://example.test/pull/65) and `build.gradle.kts`.",
            ),
            ui.messages.map { it.text },
        )
    }

    @Test
    fun canSendNeedsTextAndStaysEnabledWhileWaiting() = runBlocking {
        val client = PhoneChatFakeClient()
        val state = ChatState(client, "ses_one")

        assertFalse(phoneChatUi(state, "too early").canSend)

        state.load()

        assertFalse(phoneChatUi(state, "   ").canSend)
        assertTrue(phoneChatUi(state, "Any failures?").canSend)

        state.beginLoad()
        assertFalse(phoneChatUi(state, "during reload").canSend)
        state.load()
        assertTrue(phoneChatUi(state, "after reload").canSend)

        var waitingUi: PhoneChatUi? = null
        client.onSay = { waitingUi = phoneChatUi(state, "next") }
        assertTrue(state.send("Any failures?"))

        assertTrue(waitingUi!!.waiting)
        assertTrue(waitingUi!!.canSend)
        assertTrue(phoneChatUi(state, "next").canSend)
    }

    @Test
    fun unreachableFailureUsesTheFlagInsteadOfTheErrorRow() = runBlocking {
        val client = PhoneChatFakeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Are you there?")

        val ui = phoneChatUi(state, "")
        assertNull(ui.error)
        assertTrue(ui.bridgeOffline)
        assertEquals(listOf("Hello", "Are you there?"), ui.messages.map { it.text })
        assertEquals(MessageState.Failed, ui.messages.last().state)
    }

    @Test
    fun httpFailureKeepsTheErrorRowAndBridgeReachable() = runBlocking {
        val client = PhoneChatFakeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw BridgeResponseException(502, "model unavailable") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Are you there?")

        val ui = phoneChatUi(state, "")
        assertEquals("model unavailable", ui.error)
        assertFalse(ui.bridgeOffline)
    }

    @Test
    fun historyBubblesShowDeliveredState() = runBlocking {
        val client = PhoneChatFakeClient(
            historyResult = { listOf(Message("user", "Hello", 1), Message("assistant", "Hi", 2)) },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val messages = phoneChatUi(state, "").messages
        assertEquals(MessageState.Delivered, messages.first().state)
        assertNull(messages.last().state)
    }

    @Test
    fun failedSendTextIsRestoredWithoutLosingADraft() {
        assertEquals("Are you there?", restoreFailedSend("Are you there?", ""))
        assertEquals("Are you there? next", restoreFailedSend("Are you there?", "  next"))
    }

    @Test
    fun overlayOpensAndCloses() {
        val closed = PageOverlayState()
        assertFalse(closed.isOpen)

        val stillClosed = closed.open("   ")
        assertFalse(stillClosed.isOpen)

        val open = closed.open(" https://example.test/page ")
        assertTrue(open.isOpen)
        assertEquals("https://example.test/page", open.page)
        assertEquals("", open.title)

        assertFalse(open.close().isOpen)
    }

    @Test
    fun overlayTracksLoadingErrorRetryAndTitle() {
        val opened = PageOverlayState().open(" https://example.test/page ", " Review ")
        assertEquals("Review", opened.title)
        assertEquals(PageOverlayStatus.Loading, opened.status)
        assertNull(opened.error)

        val loaded = opened.loaded()
        assertEquals(PageOverlayStatus.Loaded, loaded.status)
        assertNull(loaded.error)

        val failed = loaded.failed("offline")
        assertEquals(PageOverlayStatus.Failed, failed.status)
        assertEquals("offline", failed.error)
        assertEquals(PageOverlayStatus.Failed, opened.failed(" ").status)
        assertEquals(PAGE_LOAD_ERROR, opened.failed(" ").error)
        assertEquals(PAGE_LOAD_ERROR, opened.failed(null).error)

        val retried = failed.retry()
        assertEquals(PageOverlayStatus.Loading, retried.status)
        assertNull(retried.error)

        val closed = retried.close()
        assertFalse(closed.isOpen)
        assertEquals(PageOverlayStatus.Loading, closed.loaded().status)
        assertFalse(closed.failed("offline").isOpen)
        assertFalse(closed.retry().isOpen)
    }
}
