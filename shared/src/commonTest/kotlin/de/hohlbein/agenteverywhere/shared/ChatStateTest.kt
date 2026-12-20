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
    var hashResult: (String) -> String? = { null },
    var updateResult: (String, String?) -> HistoryUpdate? = { _, _ -> null },
) : BridgeClient {
    val said = mutableListOf<String>()
    var onSay: () -> Unit = {}
    var historyCalls = 0
    var hashCalls = 0
    var updateCalls = 0

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> {
        historyCalls++
        return historyResult()
    }

    override fun historyHash(sessionId: String): String? {
        hashCalls++
        return hashResult(sessionId)
    }

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? {
        updateCalls++
        return updateResult(sessionId, after)
    }

    override fun say(sessionId: String, text: String): Reply {
        said += text
        onSay()
        return sayResult(text)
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
    fun keepsAllLoadedAndSentMessages() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = {
                val turn = it.removePrefix("msg")
                Reply("Answer $turn", Message("user", it, 10L), 20L)
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        repeat(3) { state.send("msg$it") }

        assertEquals(7, state.messages!!.size)
        assertEquals(
            listOf("Hello", "msg0", "Answer 0", "msg1", "Answer 1", "msg2", "Answer 2"),
            state.messages!!.map { it.text },
        )
        assertEquals(listOf(1L, 10L, 20L, 10L, 20L, 10L, 20L), state.messages!!.map { it.time })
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
    @Test
    fun cachedMessagesShowImmediatelyAndUnchangedHashSkipsHistory() = runBlocking {
        val cached = ChatCache(
            hash = "hash-1",
            messages = listOf(Message("user", "Hello", 1), Message("assistant", "Hi", 2)),
        )
        val store = MemoryChatCacheStore(mapOf("ses_one" to cached))
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-1" },
            historyResult = { error("history must not be fetched when the hash matches") },
        )
        val state = ChatState(client, "ses_one", store)

        assertEquals(cached.messages, state.messages)
        assertTrue(state.loaded)
        assertFalse(state.loading)

        state.load()

        assertEquals(cached.messages, state.messages)
        assertEquals(1, client.hashCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(0, client.updateCalls)
        assertNull(state.error)
    }

    @Test
    fun changedHashFetchesAndMergesOnlyTheNewTail() = runBlocking {
        val first = Message("user", "Hello", 1)
        val second = Message("assistant", "Hi", 2)
        val third = Message("user", "Next", 3)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(first, second))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-2" },
            updateResult = { _, after ->
                assertEquals("hash-1", after)
                HistoryUpdate(changed = true, hash = "hash-2", messages = listOf(second, third))
            },
        )
        val state = ChatState(client, "ses_one", store)

        state.load()

        assertEquals(listOf(first, second, third), state.messages)
        assertEquals(1, client.hashCalls)
        assertEquals(1, client.updateCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(ChatCache("hash-2", listOf(first, second, third)), store.load("ses_one"))
    }

    @Test
    fun resetWindowMergesWithCachedOlderPagesWithoutDuplicates() = runBlocking {
        val first = Message("user", "One", 1)
        val second = Message("assistant", "Two", 2)
        val third = Message("user", "Three", 3)
        val fourth = Message("assistant", "Four", 4)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(first, second, third))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-2" },
            updateResult = { _, _ ->
                HistoryUpdate(
                    changed = true,
                    hash = "hash-2",
                    messages = listOf(third, fourth),
                    reset = true,
                )
            },
        )
        val state = ChatState(client, "ses_one", store)

        state.load()

        assertEquals(listOf(first, second, third, fourth), state.messages)
    }

    @Test
    fun failedRefreshKeepsTheCachedCopy() = runBlocking {
        val cached = ChatCache("hash-1", listOf(Message("user", "Hello", 1)))
        val store = MemoryChatCacheStore(mapOf("ses_one" to cached))
        val client = ChatFakeBridgeClient(
            hashResult = { throw IllegalStateException("Bridge down") },
            historyResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one", store)

        state.load()

        assertEquals(cached.messages, state.messages)
        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertEquals(cached, store.load("ses_one"))
    }

    @Test
    fun corruptCacheFallsBackToTheBridge() = runBlocking {
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(Message("user", "Broken", 1)))),
        )
        store.failLoad = true
        val client = ChatFakeBridgeClient(
            updateResult = { _, after ->
                assertNull(after)
                HistoryUpdate(
                    changed = true,
                    hash = "hash-2",
                    messages = listOf(Message("user", "Fresh", 2)),
                    reset = true,
                )
            },
            historyResult = { error("legacy history must not be fetched") },
        )
        val state = ChatState(client, "ses_one", store)

        assertNull(state.messages)
        store.failLoad = false
        state.load()

        assertFalse(state.unreachable)
        assertEquals(listOf("Fresh"), state.messages!!.map { it.text })
        assertEquals(ChatCache("hash-2", listOf(Message("user", "Fresh", 2))), store.load("ses_one"))
        assertEquals(0, client.hashCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(1, client.updateCalls)
    }

    @Test
    fun firstLoadWithoutCacheUsesOneResetRequestAndSeedsTheHash() = runBlocking {
        val message = Message("user", "Hello", 1)
        val client = ChatFakeBridgeClient(
            updateResult = { _, after ->
                assertNull(after)
                HistoryUpdate(changed = true, hash = "hash-1", messages = listOf(message), reset = true)
            },
            hashResult = { error("hash endpoint must not be called without a cached hash") },
            historyResult = { error("legacy history must not be fetched") },
        )
        val store = MemoryChatCacheStore()
        val state = ChatState(client, "ses_one", store)

        state.load()

        assertEquals(listOf(message), state.messages)
        assertEquals(ChatCache("hash-1", listOf(message)), store.load("ses_one"))
        assertEquals(0, client.hashCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(1, client.updateCalls)
    }

    @Test
    fun emptyResetWindowClearsStaleCachedMessages() = runBlocking {
        val cached = ChatCache("hash-1", listOf(Message("user", "Old", 1)))
        val store = MemoryChatCacheStore(mapOf("ses_one" to cached))
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-2" },
            updateResult = { _, _ ->
                HistoryUpdate(changed = true, hash = "hash-2", messages = emptyList(), reset = true)
            },
        )
        val state = ChatState(client, "ses_one", store)

        state.load()

        assertEquals(emptyList<Message>(), state.messages)
        assertEquals(ChatCache("hash-2", emptyList()), store.load("ses_one"))
        assertEquals(0, client.historyCalls)
    }

    @Test
    fun successfulSendRefreshesStoredHashSoReopenMakesNoHistoryCall() = runBlocking {
        val first = Message("user", "Hello", 1)
        var serverHash = "hash-1"
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            hashResult = { serverHash },
            updateResult = { _, after ->
                assertNull(after)
                HistoryUpdate(changed = true, hash = "hash-1", messages = listOf(first), reset = true)
            },
            sayResult = {
                serverHash = "hash-2"
                Reply("Answer", Message("user", it, 2), 3)
            },
            historyResult = { error("history must not be fetched after a hash match") },
        )
        val state = ChatState(client, "ses_one", store)
        state.load()

        state.send("Next")

        val persisted = store.load("ses_one")!!
        assertEquals("hash-2", persisted.hash)
        assertEquals(listOf("Hello", "Next", "Answer"), persisted.messages.map { it.text })

        val reopened = ChatState(client, "ses_one", store)
        assertEquals(persisted.messages, reopened.messages)
        val hashCallsBefore = client.hashCalls
        val updateCallsBefore = client.updateCalls
        reopened.load()
        assertEquals(hashCallsBefore + 1, client.hashCalls)
        assertEquals(updateCallsBefore, client.updateCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(persisted.messages, reopened.messages)
    }

    @Test
    fun loadAndSendPersistCacheForReopen() = runBlocking {
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-1" },
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { Reply("Answer", Message("user", it, 2), 3) },
        )
        val state = ChatState(client, "ses_one", store)
        state.load()
        state.send("Next")

        val persisted = store.load("ses_one")!!
        assertEquals("hash-1", persisted.hash)
        assertEquals(listOf("Hello", "Next", "Answer"), persisted.messages.map { it.text })

        val reopened = ChatState(client, "ses_one", store)
        assertEquals(persisted.messages, reopened.messages)
    }

}
