package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

private class ChatFakeBridgeClient(
    var historyResult: () -> List<Message> = { emptyList() },
    var sayResult: (String) -> Reply = { Reply("Answer", Message("user", it, 2), 3) },
    var hashResult: (String) -> String? = { null },
    var updateResult: (String, String?) -> HistoryUpdate? = { _, _ -> null },
    var historyPageResult: (String?) -> HistoryPage? = { null },
    var pendingTurnResult: () -> PendingTurn? = { null },
    var inboxResult: () -> List<PendingMessage> = { emptyList() },
    var cancelResult: (String) -> Boolean = { true },
    var audioResult: (ByteArray) -> Reply = {
        Reply("Answer", Message("user", "voice", 2), 3)
    },
) : ChatApi {
    val said = mutableListOf<String>()
    private val saidLock = Any()
    val cancelled = mutableListOf<String>()
    var onSay: () -> Unit = {}
    var onSayAccepted: ((String, (Message) -> Unit) -> Unit)? = null
    var onAudioAccepted: ((ByteArray, (Message) -> Unit) -> Unit)? = null
    var historyCalls = 0
    var hashCalls = 0
    var updateCalls = 0
    var lastHistoryLimit: Int? = null
    var lastUpdateLimit: Int? = null
    var lastHistoryPageLimit: Int? = null
    val historyPageBefores = mutableListOf<String?>()
    var onProgress: ((String, (String) -> Unit) -> Reply)? = null
    var onProgressActivity: ((String, (String) -> Unit, (ToolActivity?) -> Unit) -> Reply)? = null
    var onAudioProgress: ((ByteArray, (String) -> Unit, (ToolActivity?) -> Unit) -> Reply)? = null
    val audioSent = mutableListOf<ByteArray>()
    var pendingTurnCalls = 0

    override fun history(sessionId: String, limit: Int): List<Message> {
        historyCalls++
        lastHistoryLimit = limit
        return historyResult()
    }

    override fun historyHash(sessionId: String): String? {
        hashCalls++
        return hashResult(sessionId)
    }

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? {
        updateCalls++
        lastUpdateLimit = limit
        return updateResult(sessionId, after)
    }

    override fun historyPage(sessionId: String, before: String?, limit: Int): HistoryPage? {
        historyPageBefores += before
        lastHistoryPageLimit = limit
        return historyPageResult(before)
    }

    override fun pendingTurn(sessionId: String): PendingTurn? {
        pendingTurnCalls++
        return pendingTurnResult()
    }

    override fun inbox(sessionId: String): List<PendingMessage> = inboxResult()

    override fun cancelInbox(sessionId: String, itemId: String): Boolean {
        cancelled += itemId
        return cancelResult(itemId)
    }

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
        withStateLock(saidLock) { said += text }
        onSay()
        onSayAccepted?.invoke(text, onAccepted)
        onProgressActivity?.let { return it(text, onPartial, onActivity) }
        return onProgress?.invoke(text, onPartial) ?: sayResult(text)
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
        audioSent += pcm16Mono16k
        onAudioAccepted?.invoke(pcm16Mono16k, onAccepted)
        onAudioProgress?.let { return it(pcm16Mono16k, onPartial, onActivity) }
        return audioResult(pcm16Mono16k)
    }
}

private suspend fun awaitChatTest(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) yield()
    }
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
    fun notifiesListenersWhenReloadRecoversFromOffline() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        var changes = 0
        val listener: () -> Unit = { changes++ }
        state.addOnChangeListener(listener)

        state.load()
        assertTrue(changes > 0)
        assertEquals("Bridge down", state.error)

        client.historyResult = { listOf(Message("user", "Back online", 1)) }
        val beforeReload = changes
        state.load()
        assertTrue(changes > beforeReload)
        assertNull(state.error)
        assertEquals(listOf("Back online"), state.messages!!.map { it.text })

        state.removeOnChangeListener(listener)
        val beforeRemoved = changes
        state.load()
        assertEquals(beforeRemoved, changes)
    }

    @Test
    fun notifiesListenersWhenLoadOlderStartsAndFinishes() = runBlocking {
        val two = Message("user", "Two", 2)
        val older = Message("user", "One", 1)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(two) },
            historyPageResult = { HistoryPage(listOf(older), next = null, hasMore = false) },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        var changes = 0
        var loadingSeenByListener = false
        state.addOnChangeListener { changes++ }
        state.addOnChangeListener { if (state.loadingOlder) loadingSeenByListener = true }

        assertTrue(state.loadOlder())

        assertTrue(loadingSeenByListener)
        assertTrue(changes >= 2)
        assertEquals(listOf("One", "Two"), state.messages!!.map { it.text })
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
    fun sendWhileWaitingIsAcceptedAndAppendsTheTurn() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val changed = mutableListOf<Boolean>()
        var waitingDuringSay = false
        var secondReply: Boolean? = null
        var nested = false
        client.onSay = {
            waitingDuringSay = waitingDuringSay || state.waiting
            if (!nested) {
                nested = true
                secondReply = runBlocking { withTimeout(5_000) { state.send("second") } }
            }
        }

        val handled = state.send("  Any failures? ") { changed += state.waiting }

        assertTrue(handled)
        assertEquals(listOf(true, false), changed)
        assertTrue(waitingDuringSay)
        assertEquals(listOf("  Any failures? ", "second"), client.said)
        assertTrue(secondReply!!)
        assertFalse(state.waiting)
        assertNull(state.error)
        // Both sends stay visible even when the bridge reuses a timestamp; the
        // repeated answer of the same combined turn is not added twice.
        assertEquals(
            listOf("user", "user", "user", "assistant"),
            state.messages!!.map { it.role },
        )
        assertEquals(
            listOf("Hello", "  Any failures? ", "second", "Answer"),
            state.messages!!.map { it.text },
            "concurrent sends keep the local send order",
        )
        assertEquals("Answer", state.messages!!.last().text)
        assertEquals(3L, state.messages!!.last().time)
    }

    @Test
    fun turnConflictIsRetriedWithoutAnErrorRow() = runBlocking {
        var attempts = 0
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = {
                attempts++
                if (attempts == 1) {
                    throw BridgeResponseException(
                        409,
                        "a turn is already running in this session",
                    )
                }
                Reply("Answer", Message("user", it, 2), 3)
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Again")

        assertEquals(2, attempts)
        assertNull(state.error)
        assertFalse(state.waiting)
    }

    @Test
    fun pendingInboxIsListedCancelledAndKeptAcrossReopen() = runBlocking {
        val one = PendingMessage("msg_1", "first")
        val two = PendingMessage("msg_2", "second", delivery = "queue")
        val inboxItems = mutableListOf(one, two)
        val client = ChatFakeBridgeClient(inboxResult = { inboxItems.toList() })
        val state = ChatState(client, "ses_one")

        state.refreshInbox()
        assertEquals(listOf(one, two), state.pending)

        // Leaving the chat and coming back reads the inbox again.
        val reopened = ChatState(client, "ses_one")
        reopened.refreshInbox()
        assertEquals(listOf(one, two), reopened.pending)

        client.cancelResult = { id ->
            if (id == "msg_2") false else {
                inboxItems.removeAll { it.id == id }
                true
            }
        }
        assertTrue(reopened.cancelPending("msg_1"))
        assertFalse(reopened.cancelPending("msg_2"))
        assertEquals(listOf(two), reopened.pending)
        assertEquals(listOf("msg_1", "msg_2"), client.cancelled)
    }

    @Test
    fun cancelPendingDoesNotSuppressRunningTurnResult() = runBlocking {
        val firstGate = CompletableDeferred<Reply>()
        val secondGate = CompletableDeferred<Reply>()
        val firstEntered = CompletableDeferred<Unit>()
        var calls = 0
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { _, _, _ ->
            calls++
            val call = calls
            if (call == 1) firstEntered.complete(Unit)
            runBlocking { withTimeout(5_000) { if (call == 1) firstGate.await() else secondGate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        withTimeout(5_000) { firstEntered.await() }
        val second = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 2 }

        // The follow-up is the only inbox item (the running turn is not in inbox).
        inboxItems += PendingMessage("msg_2", "deploy")
        state.refreshInbox()
        assertEquals(1, state.pending.size)

        // Cancel the inbox item (the follow-up). Must NOT suppress the running turn result.
        assertTrue(state.cancelPending("msg_2"))

        firstGate.complete(Reply("done", Message("user", "deploy", 1), 2))
        first.join()

        assertEquals(
            listOf("deploy", "done"),
            state.messages!!.map { it.text },
            "cancelling a queued follow-up must not hide the running turn's result",
        )

        // The follow-up was cancelled; its late result must not be appended.
        secondGate.complete(Reply("done-2", Message("user", "deploy", 3), 4))
        second.join()
        assertEquals(listOf("deploy", "done"), state.messages!!.map { it.text })
    }

    @Test
    fun cancelPendingSuppressesFollowUpWhenBridgeTrimmedTheText() = runBlocking {
        val firstGate = CompletableDeferred<Reply>()
        val secondGate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { text, _, _ ->
            runBlocking { withTimeout(5_000) { if (text == "deploy") firstGate.await() else secondGate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        val second = launch { state.send("hello ") }
        awaitChatTest { client.said.size >= 2 }

        // The bridge trims the prompt before opencode puts it in the inbox.
        inboxItems += PendingMessage("msg_2", "hello")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_2"))

        firstGate.complete(Reply("done", Message("user", "deploy", 1), 2))
        first.join()
        secondGate.complete(Reply("done-2", Message("user", "hello", 3), 4))
        second.join()

        assertEquals(
            listOf("deploy", "done"),
            state.messages!!.map { it.text },
        )
    }

    @Test
    fun cancelPendingSuppressesACancelledAudioFollowUp() = runBlocking {
        val firstGate = CompletableDeferred<Reply>()
        val audioGate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { _, _, _ ->
            runBlocking { withTimeout(5_000) { firstGate.await() } }
        }
        client.onAudioProgress = { _, _, _ ->
            runBlocking { withTimeout(5_000) { audioGate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        val audio = launch { state.sendAudio(byteArrayOf(1, 2, 3, 4)) }
        awaitChatTest { client.audioSent.size >= 1 }

        // The audio follow-up has no local transcript; its inbox row carries the transcript.
        inboxItems += PendingMessage("msg_voice", "weather tomorrow")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_voice"))

        firstGate.complete(Reply("done", Message("user", "deploy", 1), 2))
        first.join()
        audioGate.complete(Reply("voice answer", Message("user", "weather tomorrow", 3), 4))
        audio.join()

        assertEquals(
            listOf("deploy", "done"),
            state.messages!!.map { it.text },
        )
    }

    @Test
    fun cancelPendingSuppressesFollowUpSentWhileATurnRunsElsewhereById() = runBlocking {
        val gate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            pendingTurnResult = { PendingTurn(null) },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { _, _, _ ->
            runBlocking { withTimeout(5_000) { gate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()
        assertTrue(state.pendingElsewhere)

        val send = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        inboxItems += PendingMessage("msg_u2", "deploy")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_u2"))

        gate.complete(
            Reply("done", Message("user", "deploy", 1), 2, inboxId = "msg_u2"),
        )
        send.join()

        assertTrue(state.messages.orEmpty().isEmpty())
    }

    @Test
    fun cancellingARemoteFollowUpKeepsTheRemoteTurnPendingUntilHistoryReloads() = runBlocking {
        val gate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            pendingTurnResult = { PendingTurn(null) },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { _, _, _ ->
            runBlocking { withTimeout(5_000) { gate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()
        assertTrue(state.pendingElsewhere)

        val send = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        inboxItems += PendingMessage("msg_u2", "deploy")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_u2"))

        gate.complete(
            Reply("done", Message("user", "deploy", 1), 2, inboxId = "msg_u2"),
        )
        send.join()

        assertTrue(state.pendingElsewhere, "the cancelled follow-up must not clear the remote turn")
        assertTrue(state.messages.orEmpty().isEmpty())

        client.pendingTurnResult = { null }
        client.historyResult = {
            listOf(
                Message("user", "deploy", 1),
                Message("assistant", "done", 2),
            )
        }
        state.refreshPending()

        assertFalse(state.pendingElsewhere)
        assertEquals(listOf("deploy", "done"), state.messages!!.map { it.text })
    }

    @Test
    fun cancelPendingSuppressesFollowUpSentWhileATurnRunsElsewhereByText() = runBlocking {
        val gate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            pendingTurnResult = { PendingTurn(null) },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onProgressActivity = { _, _, _ ->
            runBlocking { withTimeout(5_000) { gate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()
        assertTrue(state.pendingElsewhere)

        val send = launch { state.send("deploy") }
        awaitChatTest { client.said.size >= 1 }
        inboxItems += PendingMessage("msg_u2", "deploy")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_u2"))

        gate.complete(Reply("done", Message("user", "deploy", 1), 2))
        send.join()

        assertTrue(state.messages.orEmpty().isEmpty())
    }

    @Test
    fun cancellingAnUnrelatedPendingRowDoesNotSuppressAnAudioFollowUp() = runBlocking {
        val audioGate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            pendingTurnResult = { PendingTurn(null) },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onAudioProgress = { _, _, _ ->
            runBlocking { withTimeout(5_000) { audioGate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val audio = launch { state.sendAudio(byteArrayOf(1, 2, 3, 4)) }
        awaitChatTest { client.audioSent.size >= 1 }
        // A pending text row from another device; the voice row has not appeared yet.
        inboxItems += PendingMessage("msg_other", "from phone")
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_other"))

        audioGate.complete(
            Reply(
                "voice answer",
                Message("user", "weather tomorrow", 3),
                4,
                inboxId = "msg_voice",
            ),
        )
        audio.join()

        assertEquals(
            listOf("weather tomorrow", "voice answer"),
            state.messages!!.map { it.text },
        )
    }

    @Test
    fun cancelPendingSuppressesAudioFollowUpByIdAmongOtherPendingRows() = runBlocking {
        val audioGate = CompletableDeferred<Reply>()
        val inboxItems = mutableListOf<PendingMessage>()
        val client = ChatFakeBridgeClient(
            historyResult = { emptyList<Message>() },
            pendingTurnResult = { PendingTurn(null) },
            inboxResult = { inboxItems.toList() },
            cancelResult = { id -> inboxItems.removeAll { it.id == id }; true },
        )
        client.onAudioProgress = { _, _, _ ->
            runBlocking { withTimeout(5_000) { audioGate.await() } }
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val audio = launch { state.sendAudio(byteArrayOf(1, 2, 3, 4)) }
        awaitChatTest { client.audioSent.size >= 1 }
        inboxItems += listOf(
            PendingMessage("msg_other", "from phone"),
            PendingMessage("msg_voice", "weather tomorrow"),
        )
        state.refreshInbox()
        assertTrue(state.cancelPending("msg_voice"))

        audioGate.complete(
            Reply(
                "voice answer",
                Message("user", "weather tomorrow", 3),
                4,
                inboxId = "msg_voice",
            ),
        )
        audio.join()

        assertTrue(state.messages.orEmpty().isEmpty())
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
    fun sendAudioUploadsPcmShowsPartialAndAppendsAnswer() = runBlocking {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onAudioProgress = { _, onPartial, _ ->
            onPartial("Half ")
            Reply("Half done", Message("user", "voice message", 10L), 20L)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        val changed = mutableListOf<Boolean>()
        val previews = mutableListOf<String>()

        val result = state.sendAudio(pcm) {
            changed += state.waiting
            if (state.partialAnswer.isNotEmpty()) previews += state.partialAnswer
        }

        assertEquals(AudioSendResult.SENT, result)
        assertEquals(1, client.audioSent.size)
        assertContentEquals(pcm, client.audioSent.single())
        assertTrue(changed.isNotEmpty())
        assertTrue(changed.first())
        assertFalse(changed.last())
        assertFalse(state.waiting)
        assertTrue(previews.contains("Half "))
        assertNull(state.error)
        assertEquals(
            listOf("Hello", "voice message", "Half done"),
            state.messages!!.map { it.text },
        )
        assertEquals(listOf("user", "user", "assistant"), state.messages!!.map { it.role })
        assertEquals(20L, state.messages!!.last().time)
    }

    @Test
    fun sendAudioShowsOptimisticBubbleBeforeReply() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onAudioProgress = { _, _, _ ->
            entered.complete(Unit)
            runBlocking { release.await() }
            Reply("Done", Message("user", "voice", 2), 3)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.sendAudio(byteArrayOf(1, 2)) { } }

        entered.await()
        val pending = state.messages!!.last { it.role == "user" }
        assertEquals("Voice message", pending.text)
        assertEquals(MessageState.Sending, pending.state)
        release.complete(Unit)
        job.join()

        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "voice", "Done"), messages.map { it.text })
        assertEquals(MessageState.Delivered, messages.first { it.text == "voice" }.state)
    }

    @Test
    fun reloadDuringInFlightSendAudioBeforeAcceptanceKeepsSingleBubble() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val stored = Message("user", "voice", 2, id = "m-voice")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onAudioAccepted = { _, _ ->
            runBlocking {
                entered.complete(Unit)
                release.await()
            }
        }
        client.onAudioProgress = { _, _, _ ->
            Reply("Done", Message("user", "voice", 2, id = "m-voice"), 3)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.sendAudio(byteArrayOf(1, 2)) { } }

        entered.await()
        val pending = state.messages!!.single { it.role == "user" && it.state == MessageState.Sending }
        assertEquals("Voice message", pending.text)

        client.historyResult = { listOf(hello, stored) }
        state.load()

        val userMessages = state.messages!!.filter { it.role == "user" }
        assertEquals(listOf("Hello", "voice"), userMessages.map { it.text })
        assertEquals(1, userMessages.count { it.text == "voice" })

        release.complete(Unit)
        job.join()

        val finalMessages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "voice", "Done"), finalMessages.map { it.text })
    }

    @Test
    fun reloadDuringInFlightSendBeforeAcceptanceKeepsSingleBubbleWhenTimestampsReuse() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val stored = Message("user", "voice", 1, id = "m-voice")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onAudioAccepted = { _, _ ->
            runBlocking {
                entered.complete(Unit)
                release.await()
            }
        }
        client.onAudioProgress = { _, _, _ ->
            Reply("Done", Message("user", "voice", 1, id = "m-voice"), 1)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.sendAudio(byteArrayOf(1, 2)) { } }

        entered.await()
        val pending = state.messages!!.single { it.role == "user" && it.state == MessageState.Sending }
        assertEquals("Voice message", pending.text)

        client.historyResult = { listOf(hello, stored) }
        state.load()

        val userMessages = state.messages!!.filter { it.role == "user" }
        assertEquals(listOf("Hello", "voice"), userMessages.map { it.text })
        assertEquals(1, userMessages.count { it.text == "voice" })

        release.complete(Unit)
        job.join()

        val finalMessages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "voice", "Done"), finalMessages.map { it.text })
    }

    @Test
    fun sendAudioFailureSetsErrorAndKeepsTurns() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            audioResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val result = state.sendAudio(byteArrayOf(1, 2))

        assertEquals(AudioSendResult.FAILED, result)
        assertFalse(state.waiting)
        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        val messages = state.messages!!
        assertEquals(listOf("Hello", "Voice message"), messages.map { it.text })
        assertEquals(MessageState.Failed, messages.last().state)
    }

    @Test
    fun sendAudioHttpErrorKeepsBridgeReachable() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            audioResult = { throw BridgeResponseException(502, "transcription failed") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        val result = state.sendAudio(byteArrayOf(1, 2))

        assertEquals(AudioSendResult.FAILED, result)
        assertEquals("transcription failed", state.error)
        assertFalse(state.unreachable)
    }

    @Test
    fun sendAudioIsRefusedBeforeLoadAndAcceptedWhileWaiting() = runBlocking {
        val client = ChatFakeBridgeClient()
        val state = ChatState(client, "ses_one")
        val pcm = byteArrayOf(5, 6)

        assertEquals(AudioSendResult.REFUSED, state.sendAudio(pcm))
        assertTrue(client.audioSent.isEmpty())

        client.historyResult = { listOf(Message("user", "Hello", 1)) }
        state.load()
        var nested: AudioSendResult? = null
        client.onSay = { nested = runBlocking { withTimeout(5_000) { state.sendAudio(pcm) } } }

        assertTrue(state.send("typed"))
        assertEquals(AudioSendResult.SENT, nested)
        assertEquals(1, client.audioSent.size)
    }

    @Test
    fun loadsRequestedHistoryLimit() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val state = ChatState(client, "ses_one", historyLimit = CHAT_TURNS)

        state.load()

        assertEquals(CHAT_TURNS, 10)
        assertEquals(10, client.lastHistoryLimit)
        assertEquals(10, client.lastUpdateLimit)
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
        val updateCalls = client.updateCalls

        repeat(5) { state.send("msg$it") }

        assertEquals(11, state.messages!!.size)
        assertEquals(
            listOf(
                "Hello",
                "msg0", "Answer 0", "msg1", "Answer 1", "msg2",
                "Answer 2", "msg3", "Answer 3", "msg4", "Answer 4",
            ),
            state.messages!!.map { it.text },
        )
        assertEquals(
            listOf(1L, 10L, 20L, 10L, 20L, 10L, 20L, 10L, 20L, 10L, 20L),
            state.messages!!.map { it.time },
        )
        assertEquals(0, client.hashCalls)
        assertEquals(updateCalls, client.updateCalls)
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
        assertTrue(
            previews.all {
                it.dropLast(1).map { message -> message.text } == listOf("Hello", "Question")
            },
        )
        assertTrue(previews.all { it.last().role == "assistant" && it.last().time == 0L })
        assertFalse(state.waiting)
        assertEquals("", state.partialAnswer)
        assertEquals(listOf("Hello", "Question", "First second final"), phoneChatUi(state, "").messages.map { it.text })
        assertEquals(listOf("user", "user", "assistant"), state.messages!!.map { it.role })
        assertEquals("First second final", state.messages!!.last().text)
        assertEquals(20L, state.messages!!.last().time)
    }

    @Test
    fun successfulReplyKeepsTheNextTurnsPartialPreviewWhileItPolls() = runBlocking {
        val firstGate = CompletableDeferred<Reply>()
        val secondGate = CompletableDeferred<Reply>()
        val secondEntered = CompletableDeferred<Unit>()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onProgress = { text, onPartial ->
            val call = if (text == "one") 1 else 2
            if (call == 2) secondEntered.complete(Unit)
            onPartial("Streamed $call")
            runBlocking {
                withTimeout(5_000) {
                    if (call == 1) firstGate.await() else secondGate.await()
                }
            }
            Reply("Final $call", Message("user", text, 10L * call), 20L * call)
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = launch { state.send("one") }
        awaitChatTest { client.said.size >= 1 }
        val second = launch { state.send("two") }
        withTimeout(5_000) { secondEntered.await() }
        awaitChatTest { state.partialAnswer == "Streamed 2" }

        firstGate.complete(Reply("Final 1", Message("user", "one", 10L), 20L))
        first.join()

        assertEquals("Streamed 2", state.partialAnswer)
        assertTrue(state.waiting)
        assertEquals(
            listOf("Hello", "one", "two", "Final 1"),
            state.messages!!.map { it.text },
        )
        assertEquals(MessageState.Delivered, state.messages!!.first { it.text == "one" }.state)
        assertEquals(MessageState.Sending, state.messages!!.first { it.text == "two" }.state)
        assertEquals(
            listOf("Hello", "one", "two", "Final 1", "Streamed 2"),
            phoneChatUi(state, "").messages.map { it.text },
        )

        secondGate.complete(Reply("Final 2", Message("user", "two", 20L), 30L))
        second.join()
        assertEquals("", state.partialAnswer)
        assertFalse(state.waiting)
    }

    @Test
    fun finishingATurnKeepsTheNextTurnsStreamedPreviewAndActivity() = runBlocking {
        val firstGate = CompletableDeferred<Reply>()
        val secondGate = CompletableDeferred<Reply>()
        val secondEntered = CompletableDeferred<Unit>()
        val firstActivity = ToolActivity("shell", "Shell", "running", "pytest")
        val secondActivity = ToolActivity("read", "Read", "running", "bridge.py")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onProgressActivity = { text, onPartial, onActivity ->
            val call = if (text == "one") 1 else 2
            if (call == 1) {
                onPartial("Turn A")
                onActivity(firstActivity)
            } else {
                onPartial("Turn B")
                onActivity(secondActivity)
                secondEntered.complete(Unit)
            }
            runBlocking {
                withTimeout(5_000) {
                    if (call == 1) firstGate.await() else secondGate.await()
                }
            }
            Reply("Final $call", Message("user", text, 10L * call), 20L * call)
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = launch { state.send("one") }
        awaitChatTest { state.partialAnswer == "Turn A" }
        val second = launch { state.send("two") }
        withTimeout(5_000) { secondEntered.await() }
        awaitChatTest { state.partialAnswer == "Turn B" }
        assertEquals(secondActivity, state.activity)

        firstGate.complete(Reply("Final A", Message("user", "one", 10L), 20L))
        first.join()

        assertEquals("Turn B", state.partialAnswer)
        assertEquals(secondActivity, state.activity)
        assertEquals(ActivityState.Running(secondActivity), state.activityState)
        assertTrue(state.waiting)

        secondGate.complete(Reply("Final B", Message("user", "two", 20L), 30L))
        second.join()

        assertEquals("", state.partialAnswer)
        assertNull(state.activity)
        assertFalse(state.waiting)
    }

    @Test
    fun partialAnswerKeepsMarkdownForTheRenderer() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        client.onProgress = { text, onPartial ->
            onPartial("## Plan\n\n- **one**")
            Reply("## Plan\n\n- **one**\n- two", Message("user", text, 10L), 20L)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        var partialText: String? = null
        state.send("Question") {
            if (state.partialAnswer.isNotEmpty()) {
                partialText = phoneChatUi(state, "").messages.last().text
            }
        }

        assertEquals("## Plan\n\n- **one**", partialText)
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

        assertFalse(answered)
        assertTrue(previewSeen)
        assertEquals("", state.partialAnswer)
        assertFalse(state.waiting)
        assertEquals("turn failed", state.error)
        assertFalse(state.unreachable)
        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Question"), messages.map { it.text })
        assertEquals(MessageState.Failed, messages.last().state)
    }

    @Test
    fun activityStateMovesFromThinkingToToolAndBackToNone() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val read = ToolActivity("read", "Read", "running", "bridge.py")
        client.onProgressActivity = { text, _, onActivity ->
            onActivity(shell)
            onActivity(shell)
            onActivity(read)
            Reply("Done", Message("user", text, 10), 20)
        }
        val state = ChatState(client, "ses_one")
        state.load()
        assertEquals(ActivityState.None, state.activityState)

        val seen = mutableListOf<ActivityState>()
        val seenUi = mutableListOf<ActivityState>()
        val handled = state.send("Question") {
            seen += state.activityState
            seenUi += phoneChatUi(state, "").activity
        }

        assertTrue(handled)
        assertEquals(
            listOf(
                ActivityState.Thinking,
                ActivityState.Running(shell),
                ActivityState.Running(read),
                ActivityState.None,
            ),
            seen,
        )
        assertEquals(seen, seenUi)
        assertNull(state.activity)
        assertFalse(state.waiting)
    }

    @Test
    fun failedSendClearsTheActivity() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val tool = ToolActivity("execute", "Execute", "running", "print(1)")
        client.onProgressActivity = { _, _, onActivity ->
            onActivity(tool)
            throw BridgeResponseException(502, "turn failed")
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val seen = mutableListOf<ActivityState>()
        state.send("Question") { seen += state.activityState }

        assertEquals(
            listOf(ActivityState.Thinking, ActivityState.Running(tool), ActivityState.None),
            seen,
        )
        assertEquals("turn failed", state.error)
        assertNull(state.activity)
    }

    @Test
    fun noActivityOutsideATurnShowsNothing() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = {
                listOf(
                    Message("user", "Hello", 1),
                    Message(
                        "assistant",
                        "Done",
                        2,
                        activity = ToolActivity("shell", "Shell", "completed", "ls"),
                    ),
                )
            },
        )
        val state = ChatState(client, "ses_one")

        state.load()

        assertEquals(ToolActivity("shell", "Shell", "completed", "ls"), state.messages!!.last().activity)
        assertEquals(ActivityState.None, state.activityState)
        assertEquals(ActivityState.None, phoneChatUi(state, "").activity)
    }

    @Test
    fun loadUsesPendingTurnActivityForATurnRunningElsewhere() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val state = ChatState(client, "ses_one")

        state.load()

        assertEquals(shell, state.activity)
        assertTrue(state.pendingElsewhere)
        assertEquals(ActivityState.Running(shell), state.activityState)
        assertEquals(ActivityState.Running(shell), phoneChatUi(state, "").activity)
        assertFalse(state.waiting)

        val historyShell = ToolActivity("read", "Read", "completed", "bridge.py")
        client.historyResult = {
            listOf(
                Message("user", "Hello", 1),
                Message("assistant", "Partial", 2, activity = historyShell),
            )
        }
        client.pendingTurnResult = { PendingTurn(null) }
        state.load()

        assertEquals(ActivityState.Thinking, state.activityState)
        assertNull(state.activity)
        assertEquals(historyShell, state.messages!!.last().activity)

        client.pendingTurnResult = { null }
        state.load()

        assertEquals(ActivityState.None, state.activityState)
        assertNull(state.activity)
        assertFalse(state.pendingElsewhere)
    }

    @Test
    fun refreshPendingFollowsToolChangesAndReloadsWhenTurnEnds() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val read = ToolActivity("read", "Read", "running", "bridge.py")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        client.pendingTurnResult = { PendingTurn(read) }
        state.refreshPending()

        assertEquals(ActivityState.Running(read), state.activityState)
        assertTrue(state.pendingElsewhere)

        client.pendingTurnResult = { null }
        client.historyResult = {
            listOf(
                Message("user", "Hello", 1),
                Message("assistant", "Done", 2),
            )
        }
        state.refreshPending()

        assertEquals(ActivityState.None, state.activityState)
        assertNull(state.activity)
        assertFalse(state.pendingElsewhere)
        assertEquals(listOf("Hello", "Done"), state.messages!!.map { it.text })
    }

    @Test
    fun refreshPendingSkipsHistoryReloadWhenASendStartsDuringThePendingCheck() = runBlocking {
        val pendingEntered = CompletableDeferred<Unit>()
        val releasePending = CompletableDeferred<Unit>()
        val sendGate = CompletableDeferred<Reply>()
        var blockPending = false
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(null) },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        assertTrue(state.pendingElsewhere)

        client.pendingTurnResult = {
            if (blockPending) {
                blockPending = false
                runBlocking {
                    withTimeout(5_000) {
                        pendingEntered.complete(Unit)
                        releasePending.await()
                    }
                }
            }
            null
        }
        client.onProgressActivity = { _, _, _ ->
            runBlocking { withTimeout(5_000) { sendGate.await() } }
        }
        blockPending = true
        val refresh = launch { state.refreshPending() }
        withTimeout(5_000) { pendingEntered.await() }

        val historyCallsBefore = client.historyCalls
        val send = launch { state.send("Next") }
        awaitChatTest { client.said.size >= 1 }
        assertTrue(state.waiting)

        releasePending.complete(Unit)
        refresh.join()

        assertEquals(historyCallsBefore, client.historyCalls)
        assertTrue(state.pendingElsewhere)

        sendGate.complete(Reply("Answer", Message("user", "Next", 2), 3))
        send.join()
        assertEquals(listOf("Hello", "Next", "Answer"), state.messages!!.map { it.text })
    }

    @Test
    fun refreshPendingTreatsAReachableTurnErrorAsEnded() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        assertTrue(state.pendingElsewhere)

        client.pendingTurnResult = { throw BridgeResponseException(502, "turn failed") }
        client.historyResult = {
            listOf(
                Message("user", "Hello", 1),
                Message("assistant", "Done", 2),
            )
        }
        val historyCallsBefore = client.historyCalls
        state.refreshPending()

        assertFalse(state.pendingElsewhere)
        assertNull(state.activity)
        assertEquals(ActivityState.None, state.activityState)
        assertTrue(client.historyCalls > historyCallsBefore)
        assertEquals(listOf("Hello", "Done"), state.messages!!.map { it.text })
    }

    @Test
    fun rejectedSendKeepsTheRemotePendingActivity() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
            sayResult = {
                throw BridgeResponseException(502, "turn failed")
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Another question")

        assertFalse(state.waiting)
        assertEquals("turn failed", state.error)
        assertTrue(state.pendingElsewhere)
        assertEquals(ActivityState.Running(shell), state.activityState)
        assertEquals(shell, state.activity)
    }

    @Test
    fun failedLoadClearsARemotePendingActivity() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(ToolActivity("shell", "Shell", "running", "ls")) },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        val expected = ToolActivity("shell", "Shell", "running", "ls")
        assertEquals(ActivityState.Running(expected), state.activityState)

        client.historyResult = { throw IllegalStateException("Bridge down") }
        state.load()

        assertEquals(ActivityState.None, state.activityState)
        assertNull(state.activity)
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
        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Are you there?"), messages.map { it.text })
        assertEquals(MessageState.Failed, messages.last().state)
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
        assertEquals(
            ChatCache("hash-2", listOf(first, second, third)),
            store.load("ses_one"),
        )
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
        assertEquals(
            ChatCache("hash-2", listOf(Message("user", "Fresh", 2))),
            store.load("ses_one"),
        )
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
        assertEquals(
            ChatCache("hash-1", listOf(message)),
            store.load("ses_one"),
        )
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
        assertEquals(ChatCache("hash-2", emptyList(), olderExhausted = true), store.load("ses_one"))
        assertEquals(0, client.historyCalls)
    }

    @Test
    fun sendKeepsOldHashAndReopenFetchesOnlyTheNewTailWithoutDuplicates() = runBlocking {
        val first = Message("user", "Hello", 1)
        val ownUser = Message("user", "Next", 2)
        val ownAnswer = Message("assistant", "Answer", 3)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(first))),
        )
        var serverHash = "hash-1"
        val client = ChatFakeBridgeClient(
            hashResult = { serverHash },
            updateResult = { _, after ->
                assertEquals("hash-1", after)
                HistoryUpdate(changed = true, hash = "hash-2", messages = listOf(ownUser, ownAnswer))
            },
            sayResult = {
                serverHash = "hash-2"
                Reply("Answer", ownUser, 3)
            },
            historyResult = { error("history must not be fetched after a hash match") },
        )
        val state = ChatState(client, "ses_one", store)
        assertTrue(state.loaded)

        state.send("Next")

        assertEquals(0, client.hashCalls)
        assertEquals(0, client.updateCalls)
        assertEquals(0, client.historyCalls)
        val persisted = store.load("ses_one")!!
        assertEquals("hash-1", persisted.hash)
        assertEquals(listOf("Hello", "Next", "Answer"), persisted.messages.map { it.text })

        val reopened = ChatState(client, "ses_one", store)
        assertEquals(persisted.messages, reopened.messages)
        reopened.load()

        assertEquals(1, client.hashCalls)
        assertEquals(1, client.updateCalls)
        assertEquals(0, client.historyCalls)
        assertEquals(listOf("Hello", "Next", "Answer"), reopened.messages!!.map { it.text })
        assertEquals(
            ChatCache("hash-2", listOf(first, ownUser, ownAnswer)),
            store.load("ses_one"),
        )
    }

    @Test
    fun reopenAfterSendAlsoMergesOtherChannelsMessagesBeforeOwnTurn() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val reply = Message("assistant", "Hi", 2)
        val otherUser = Message("user", "Other device", 3)
        val otherAnswer = Message("assistant", "Other answer", 4)
        val ownUser = Message("user", "Next", 5)
        val ownAnswer = Message("assistant", "Answer", 6)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(hello, reply))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-2" },
            updateResult = { _, after ->
                assertEquals("hash-1", after)
                HistoryUpdate(
                    changed = true,
                    hash = "hash-2",
                    messages = listOf(otherUser, otherAnswer, ownUser, ownAnswer),
                )
            },
            sayResult = { Reply("Answer", ownUser, 6) },
        )
        val state = ChatState(client, "ses_one", store)

        state.send("Next")
        state.load()

        assertEquals(
            listOf(hello, reply, otherUser, otherAnswer, ownUser, ownAnswer),
            state.messages,
        )
    }

    @Test
    fun twoSendsAroundARemoteTurnReopenWithoutDuplicatingTheFirstSend() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val firstUser = Message("user", "First", 2)
        val firstAnswer = Message("assistant", "First answer", 3)
        val remote = Message("user", "Other device", 4)
        val secondUser = Message("user", "Second", 5)
        val secondAnswer = Message("assistant", "Second answer", 6)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(hello))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-2" },
            updateResult = { _, after ->
                assertEquals("hash-1", after)
                HistoryUpdate(
                    changed = true,
                    hash = "hash-2",
                    messages = listOf(firstUser, firstAnswer, remote, secondUser, secondAnswer),
                )
            },
            sayResult = { text ->
                if (text == "First") {
                    Reply("First answer", firstUser, 3)
                } else {
                    Reply("Second answer", secondUser, 6)
                }
            },
        )
        val state = ChatState(client, "ses_one", store)

        state.send("First")
        state.send("Second")
        state.load()

        assertEquals(
            listOf(hello, firstUser, firstAnswer, remote, secondUser, secondAnswer),
            state.messages,
        )
    }

    @Test
    fun steeredFollowUpReconcilesItsArrivalTimeWithHistoryOnReopen() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val firstUser = Message("user", "one", 1000)
        val secondArrival = Message("user", "two", 1100)
        val secondDelivered = Message("user", "two", 1950)
        val answer = Message("assistant", "Combined answer", 2050)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(hello))),
        )
        val firstGate = CompletableDeferred<Reply>()
        val secondGate = CompletableDeferred<Reply>()
        var serverHash = "hash-1"
        val client = ChatFakeBridgeClient(
            hashResult = { serverHash },
            updateResult = { _, after ->
                assertEquals("hash-1", after)
                HistoryUpdate(
                    changed = true,
                    hash = "hash-2",
                    messages = listOf(firstUser, secondDelivered, answer),
                )
            },
            historyResult = { error("history must not be fetched after a hash match") },
        )
        client.onProgressActivity = { text, _, _ ->
            runBlocking { withTimeout(5_000) { if (text == "one") firstGate.await() else secondGate.await() } }
        }
        val state = ChatState(client, "ses_one", store)
        assertEquals(listOf(hello), state.messages)

        val first = launch { state.send("one") }
        awaitChatTest { client.said.size >= 1 }
        val second = launch { state.send("two") }
        awaitChatTest { client.said.size >= 2 }

        // The follow-up poll returns first but stays behind its earlier send.
        secondGate.complete(Reply("Combined answer", secondArrival, 2050))
        kotlinx.coroutines.yield()
        firstGate.complete(Reply("Combined answer", firstUser, 2050))
        first.join()
        second.join()
        serverHash = "hash-2"
        assertEquals(
            listOf("Hello", "one", "two", "Combined answer"),
            state.messages!!.map { it.text },
        )
        assertTrue(state.messages!!.first { it.text == "two" }.provisional)

        val appended = store.load("ses_one")!!
        assertEquals("hash-1", appended.hash)
        assertTrue(appended.messages.first { it.text == "two" }.provisional)

        val reopened = ChatState(client, "ses_one", store)
        reopened.load()

        assertEquals(
            listOf(hello, firstUser, secondDelivered, answer),
            reopened.messages,
        )
        assertEquals(
            ChatCache("hash-2", listOf(hello, firstUser, secondDelivered, answer)),
            store.load("ses_one"),
        )
    }

    @Test
    fun sendWithoutCacheSkipsTheHashAndHistoryRequests() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            hashResult = { error("hash must not be called without a cache") },
            updateResult = { _, _ -> error("update must not be called without a cache") },
        )
        val state = ChatState(client, "ses_one")
        state.load()
        val hashCalls = client.hashCalls
        val updateCalls = client.updateCalls
        val historyCalls = client.historyCalls
        assertEquals(1, historyCalls)

        state.send("Next")

        assertEquals(hashCalls, client.hashCalls)
        assertEquals(updateCalls, client.updateCalls)
        assertEquals(historyCalls, client.historyCalls)
    }

    @Test
    fun loadAndSendPersistCacheForReopen() = runBlocking {
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            updateResult = { _, after ->
                assertNull(after)
                HistoryUpdate(
                    changed = true,
                    hash = "hash-1",
                    messages = listOf(Message("user", "Hello", 1)),
                    reset = true,
                )
            },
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

    @Test
    fun loadOlderPrependsTheOlderPageSavesCacheAndReachesStartOfSession() = runBlocking {
        val two = Message("user", "Two", 2)
        val three = Message("assistant", "Three", 3)
        val olderOne = Message("user", "One", 1)
        val olderTwo = Message("assistant", "One answer", 1)
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(two, three) },
            historyPageResult = {
                HistoryPage(listOf(olderOne, olderTwo), next = null, hasMore = false)
            },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 2)
        state.load()
        assertTrue(state.hasMoreOlder)
        assertTrue(phoneChatUi(state, "").hasMoreOlder)
        var loadingWhileFetching = false
        client.historyPageResult = {
            loadingWhileFetching = state.loadingOlder
            HistoryPage(listOf(olderOne, olderTwo), next = null, hasMore = false)
        }

        assertTrue(state.loadOlder())

        assertTrue(loadingWhileFetching)
        assertFalse(state.loadingOlder)
        assertFalse(state.hasMoreOlder)
        assertEquals(listOf("One", "One answer", "Two", "Three"), state.messages!!.map { it.text })
        assertEquals(listOf<String?>(null), client.historyPageBefores)
        assertEquals(CHAT_OLDER_PAGE, client.lastHistoryPageLimit)
        assertEquals(state.messages, store.load("ses_one")!!.messages)
        assertFalse(phoneChatUi(state, "").hasMoreOlder)
    }

    @Test
    fun loadOlderWalksOverlappingNewestPagesUntilNewOlderMessagesAppear() = runBlocking {
        val one = Message("user", "One", 1)
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val four = Message("assistant", "Four", 4)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(three, four) },
            historyPageResult = { before ->
                when (before) {
                    null -> HistoryPage(listOf(three, four), next = "c1", hasMore = true)
                    else -> HistoryPage(listOf(one, two), next = null, hasMore = false)
                }
            },
        )
        val state = ChatState(client, "ses_one", historyLimit = 2)
        state.load()

        state.loadOlder()

        assertEquals(listOf(one, two, three, four), state.messages)
        assertEquals(listOf<String?>(null, "c1"), client.historyPageBefores)
        assertFalse(state.hasMoreOlder)
    }

    @Test
    fun loadOlderAppendsANewerMessageWhileWalkingToTheOlderPage() = runBlocking {
        val one = Message("user", "One", 1)
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val newer = Message("user", "Newer", 4)
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(two, three) },
            historyPageResult = { before ->
                when (before) {
                    null -> HistoryPage(listOf(two, three, newer), next = "c1", hasMore = true)
                    else -> HistoryPage(listOf(one), next = null, hasMore = false)
                }
            },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 2)
        state.load()

        assertTrue(state.loadOlder())

        assertEquals(listOf(one, two, three, newer), state.messages)
        assertEquals(listOf(one, two, three, newer), store.load("ses_one")!!.messages)
        assertEquals(listOf<String?>(null, "c1"), client.historyPageBefores)
        assertFalse(state.hasMoreOlder)
    }

    @Test
    fun loadOlderUsesTheCursorFromThePreviousPage() = runBlocking {
        val one = Message("user", "One", 1)
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val four = Message("assistant", "Four", 4)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(three, four) },
            historyPageResult = { before ->
                when (before) {
                    null -> HistoryPage(listOf(one, two), next = "older", hasMore = true)
                    else -> HistoryPage(listOf(Message("user", "Zero", 0)), next = null, hasMore = false)
                }
            },
        )
        val state = ChatState(client, "ses_one", historyLimit = 2)
        state.load()

        state.loadOlder()
        assertTrue(state.hasMoreOlder)
        state.loadOlder()

        assertEquals(listOf<String?>(null, "older"), client.historyPageBefores)
        assertEquals(listOf("Zero", "One", "Two", "Three", "Four"), state.messages!!.map { it.text })
        assertFalse(state.hasMoreOlder)
    }

    @Test
    fun loadOlderFailureKeepsLoadedMessagesAndAllowsRetry() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            historyPageResult = { throw IllegalStateException("Bridge down") },
        )
        val state = ChatState(client, "ses_one", historyLimit = 1)
        state.load()
        assertTrue(state.hasMoreOlder)

        assertFalse(state.loadOlder())

        assertEquals(listOf(hello), state.messages)
        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertTrue(state.hasMoreOlder)
        assertFalse(state.loadingOlder)

        client.historyPageResult = {
            HistoryPage(listOf(Message("user", "Older", 0)), next = null, hasMore = false)
        }
        assertTrue(state.loadOlder())

        assertNull(state.error)
        assertFalse(state.unreachable)
        assertEquals(listOf("Older", "Hello"), state.messages!!.map { it.text })
        assertFalse(state.hasMoreOlder)
    }

    @Test
    fun cancelledLoadOlderClearsTheLoadingFlag() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            historyPageResult = {
                started.complete(Unit)
                runBlocking { withTimeout(5_000) { release.await() } }
                HistoryPage(listOf(Message("user", "Older", 0)), next = null, hasMore = false)
            },
        )
        val state = ChatState(client, "ses_one", historyLimit = 1)
        state.load()
        assertTrue(state.hasMoreOlder)

        val job = launch { state.loadOlder() }
        withTimeout(5_000) { started.await() }
        assertTrue(state.loadingOlder)
        job.cancel()
        release.complete(Unit)
        job.join()

        assertFalse(state.loadingOlder)
        assertTrue(state.hasMoreOlder)
        assertEquals(listOf("Hello"), state.messages!!.map { it.text })
    }

    @Test
    fun loadOlderEndsAtStartOfSessionWhenThePageIsEmpty() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            historyPageResult = { HistoryPage(emptyList(), next = null, hasMore = false) },
        )
        val state = ChatState(client, "ses_one", historyLimit = 1)
        state.load()

        assertTrue(state.loadOlder())

        assertEquals(1, state.messages!!.size)
        assertFalse(state.hasMoreOlder)
        assertNull(state.error)
    }

    @Test
    fun loadOlderKeepsTheHistoryHashAndMergesIntoTheCachedOlderPages() = runBlocking {
        val three = Message("user", "Three", 3)
        val four = Message("assistant", "Four", 4)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(three, four))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-1" },
            historyPageResult = {
                HistoryPage(
                    listOf(Message("user", "One", 1), Message("assistant", "Two", 2)),
                    next = null,
                    hasMore = false,
                )
            },
            historyResult = { error("history must not be fetched when the hash matches") },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 2)

        state.load()
        assertTrue(state.hasMoreOlder)
        state.loadOlder()

        val expected = listOf(
            Message("user", "One", 1),
            Message("assistant", "Two", 2),
            three,
            four,
        )
        assertEquals(expected, state.messages)
        assertEquals(
            ChatCache(
                hash = "hash-1",
                messages = expected,
                olderExhausted = true,
            ),
            store.load("ses_one"),
        )
    }

    @Test
    fun loadOlderMergesIntoMessagesAppendedWhileThePageWasInFlight() = runBlocking {
        val two = Message("user", "Two", 2)
        val three = Message("assistant", "Three", 3)
        val older = Message("user", "One", 1)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(two, three) },
            sayResult = { Reply("Answer", Message("user", it, 4), 5) },
        )
        val state = ChatState(client, "ses_one", historyLimit = 2)
        state.load()
        client.historyPageResult = {
            runBlocking { withTimeout(5_000) { state.send("Question") } }
            HistoryPage(listOf(older), next = null, hasMore = false)
        }

        assertTrue(state.loadOlder())

        assertEquals(
            listOf("One", "Two", "Three", "Question", "Answer"),
            state.messages!!.map { it.text },
        )
    }

    @Test
    fun reopenedFullyLoadedChatStaysExhaustedAndShowsStartOfSession() = runBlocking {
        val one = Message("user", "One", 1)
        val two = Message("user", "Two", 2)
        val three = Message("assistant", "Three", 3)
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(two, three) },
            historyPageResult = {
                HistoryPage(listOf(one), next = null, hasMore = false)
            },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 2)
        state.load()
        assertTrue(state.hasMoreOlder)
        assertTrue(state.loadOlder())
        assertFalse(state.hasMoreOlder)
        val pagesFetched = client.historyPageBefores.size

        val persisted = store.load("ses_one")!!
        assertTrue(persisted.olderExhausted)
        val reopened = ChatState(client, "ses_one", store, historyLimit = 2)

        assertFalse(reopened.hasMoreOlder)
        assertFalse(phoneChatUi(reopened, "").hasMoreOlder)
        reopened.load()
        assertFalse(reopened.hasMoreOlder)
        assertEquals(pagesFetched, client.historyPageBefores.size)
        assertEquals(listOf("One", "Two", "Three"), reopened.messages!!.map { it.text })
    }

    @Test
    fun rawLimitedFirstWindowBelowHistoryLimitKeepsOlderPagesAvailable() = runBlocking {
        val older = listOf(
            Message("user", "One", 1),
            Message("assistant", "Two", 2),
        )
        val visible = (10..14).map {
            Message(if (it % 2 == 0) "user" else "assistant", "m$it", it.toLong())
        }
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            updateResult = { _, after ->
                assertNull(after)
                HistoryUpdate(changed = true, hash = "hash-1", messages = visible, reset = true)
            },
            hashResult = { "hash-1" },
            historyPageResult = { before ->
                assertNull(before)
                HistoryPage(older, next = null, hasMore = false)
            },
            historyResult = { error("legacy history must not be fetched") },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = CHAT_HISTORY_LIMIT)

        state.load()

        assertTrue(state.hasMoreOlder)
        assertFalse(store.load("ses_one")!!.olderExhausted)
        val reopened = ChatState(client, "ses_one", store, historyLimit = CHAT_HISTORY_LIMIT)
        assertTrue(reopened.hasMoreOlder)
        reopened.load()
        assertTrue(reopened.hasMoreOlder)
        assertTrue(reopened.loadOlder())
        assertEquals(older + visible, reopened.messages)
        assertFalse(reopened.hasMoreOlder)
        assertTrue(store.load("ses_one")!!.olderExhausted)
    }

    @Test
    fun loadOlderDropsBoundaryMessagesRepeatedAcrossRawPages() = runBlocking {
        fun page(from: Int, to: Int) = (from..to).map {
            Message(if (it % 2 == 0) "user" else "assistant", "m$it", it.toLong())
        }
        val loaded = page(151, 250)
        val client = ChatFakeBridgeClient(
            historyResult = { loaded },
            historyPageResult = { before ->
                when (before) {
                    null -> HistoryPage(page(231, 250), next = "c1", hasMore = true)
                    "c1" -> HistoryPage(page(211, 231), next = "c2", hasMore = true)
                    "c2" -> HistoryPage(page(191, 211), next = "c3", hasMore = true)
                    "c3" -> HistoryPage(page(171, 191), next = "c4", hasMore = true)
                    "c4" -> HistoryPage(page(151, 172), next = "c5", hasMore = true)
                    else -> HistoryPage(page(131, 152), next = null, hasMore = false)
                }
            },
        )
        val state = ChatState(client, "ses_one", historyLimit = 100)
        state.load()
        assertTrue(state.hasMoreOlder)

        assertTrue(state.loadOlder())

        assertEquals(page(131, 250), state.messages)
    }

    @Test
    fun reloadKeepsTheOlderCursorAndReopenUsesIt() = runBlocking {
        val one = Message("user", "One", 1)
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val four = Message("assistant", "Four", 4)
        val zero = Message("user", "Zero", 0)
        val store = MemoryChatCacheStore(
            mapOf("ses_one" to ChatCache("hash-1", listOf(three, four))),
        )
        val client = ChatFakeBridgeClient(
            hashResult = { "hash-1" },
            historyPageResult = { before ->
                when (before) {
                    null -> HistoryPage(listOf(one, two), next = "cursor-2", hasMore = true)
                    else -> HistoryPage(listOf(zero), next = null, hasMore = false)
                }
            },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 2)
        state.load()
        assertTrue(state.loadOlder())
        state.load()

        val persisted = store.load("ses_one")!!
        assertEquals("cursor-2", persisted.olderNext)
        assertFalse(persisted.olderExhausted)

        val reopened = ChatState(client, "ses_one", store, historyLimit = 2)
        assertTrue(reopened.hasMoreOlder)
        reopened.load()
        assertTrue(reopened.loadOlder())

        assertEquals(listOf<String?>(null, "cursor-2"), client.historyPageBefores)
        assertEquals(
            listOf("Zero", "One", "Two", "Three", "Four"),
            reopened.messages!!.map { it.text },
        )
        assertFalse(reopened.hasMoreOlder)
    }

    @Test
    fun unsupportedHistoryPageKeepsOlderPagesAvailableWithoutPersistingExhaustion() = runBlocking {
        val one = Message("user", "One", 1)
        val store = MemoryChatCacheStore()
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(one) },
            historyPageResult = { null },
        )
        val state = ChatState(client, "ses_one", store, historyLimit = 1)
        state.load()
        assertTrue(state.hasMoreOlder)

        assertFalse(state.loadOlder())

        assertTrue(state.hasMoreOlder)
        assertNull(state.error)
        assertEquals(listOf(one), state.messages)
        assertTrue(phoneChatUi(state, "").hasMoreOlder)
        val cached = store.load("ses_one")!!
        assertFalse(cached.olderExhausted)
        assertNull(cached.olderNext)

        val reopened = ChatState(client, "ses_one", store, historyLimit = 1)
        assertTrue(reopened.hasMoreOlder)
    }

    @Test
    fun sendKeepsLavishPageOnTurnMessages() = runBlocking {
        val url = "https://opencode-server.tail310833.ts.net:4387/session/abc"
        val client = ChatFakeBridgeClient(
            sayResult = { text ->
                Reply(
                    answer = "Review ready",
                    user = Message("user", text, 2, page = url),
                    time = 3,
                    page = url,
                )
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Show it")

        assertEquals(listOf(url, url), state.messages!!.map { it.page })
    }

    @Test
    fun sendShowsOptimisticSendingQueuedAndDeliveredStates() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val entered = CompletableDeferred<Unit>()
        val acceptedGate = CompletableDeferred<Unit>()
        val queuedSeen = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            entered.complete(Unit)
            runBlocking { acceptedGate.await() }
            onAccepted(Message("user", text, 10, id = "m1"))
            runBlocking { finishGate.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", it, 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one")
        state.load()
        val states = mutableListOf<MessageState?>()
        val job = launch {
            state.send("Optimistic") {
                val message = phoneChatUi(state, "").messages
                    .lastOrNull { it.text == "Optimistic" }
                if (message != null && states.lastOrNull() != message.state) {
                    states += message.state
                }
                if (message?.state == MessageState.Queued) queuedSeen.complete(Unit)
            }
        }

        entered.await()
        assertEquals(MessageState.Sending, phoneChatUi(state, "").messages.last().state)
        acceptedGate.complete(Unit)
        queuedSeen.await()
        assertEquals(MessageState.Queued, phoneChatUi(state, "").messages.last().state)
        finishGate.complete(Unit)
        job.join()

        val last = phoneChatUi(state, "").messages.last { it.role == "user" }
        assertEquals("Optimistic", last.text)
        assertEquals(MessageState.Delivered, last.state)
        assertEquals(
            listOf<MessageState?>(MessageState.Sending, MessageState.Queued, MessageState.Delivered),
            states,
        )
        assertTrue(state.messages!!.none { it.state == MessageState.Sending })
    }

    @Test
    fun reloadReconcilesQueuedOptimisticMessageByMessageIdWithoutDuplicates() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val client = ChatFakeBridgeClient(historyResult = { listOf(hello) })
        val acceptedGate = CompletableDeferred<Unit>()
        val queuedSeen = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            runBlocking { acceptedGate.await() }
            onAccepted(Message("user", text, 10, id = "m1"))
            runBlocking { release.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", it, 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch {
            state.send("Optimistic") {
                if (phoneChatUi(state, "").messages.lastOrNull { it.text == "Optimistic" }?.state ==
                    MessageState.Queued
                ) {
                    queuedSeen.complete(Unit)
                }
            }
        }
        acceptedGate.complete(Unit)
        queuedSeen.await()

        val stored = Message("user", "Optimistic", 10, id = "m1")
        client.historyResult = { listOf(hello, stored) }
        state.load()

        val reloaded = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Optimistic"), reloaded.map { it.text })
        assertEquals(MessageState.Delivered, reloaded.last().state)

        release.complete(Unit)
        job.join()

        val finished = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Optimistic", "Answer"), finished.map { it.text })
        assertEquals(1, finished.count { it.text == "Optimistic" })
    }

    @Test
    fun retryAfterFailedSendReplacesTheFailedBubble() = runBlocking {
        val hello = Message("user", "Hello", 1)
        var attempts = 0
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            sayResult = { text ->
                attempts++
                if (attempts == 1) {
                    throw BridgeResponseException(503, "Send failed")
                }
                Reply("Answer", Message("user", text.trim(), 10, id = "m1"), 20)
            },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Please retry this")
        val failed = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Please retry this"), failed.map { it.text })
        assertEquals(MessageState.Failed, failed.last().state)

        state.send("Please retry this")

        val ui = phoneChatUi(state, "")
        assertEquals(
            listOf("Hello", "Please retry this", "Answer"),
            ui.messages.map { it.text },
        )
        assertEquals(1, ui.messages.count { it.role == "user" && it.text == "Please retry this" })
        assertEquals(MessageState.Delivered, ui.messages.last { it.role == "user" }.state)
    }

    @Test
    fun loadOlderReconcilesAQueuedOptimisticMessageWithTheNewerPage() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val older = Message("user", "Older", 0)
        val stored = Message("user", "Optimistic", 10, id = "m1")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            historyPageResult = {
                HistoryPage(listOf(older, hello, stored), next = null, hasMore = false)
            },
        )
        val acceptedGate = CompletableDeferred<Unit>()
        val queuedSeen = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            runBlocking { acceptedGate.await() }
            onAccepted(Message("user", text, 10, id = "m1"))
            runBlocking { release.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", it, 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one", historyLimit = 1)
        state.load()
        val job = launch {
            state.send("Optimistic") {
                val last = phoneChatUi(state, "").messages.lastOrNull()
                if (last?.text == "Optimistic" && last.state == MessageState.Queued) {
                    queuedSeen.complete(Unit)
                }
            }
        }
        acceptedGate.complete(Unit)
        queuedSeen.await()

        assertTrue(state.loadOlder())

        val optimistic = phoneChatUi(state, "").messages.filter { it.text == "Optimistic" }
        assertEquals(1, optimistic.size)
        assertEquals(MessageState.Delivered, optimistic.single().state)
        assertEquals(
            listOf("Older", "Hello", "Optimistic"),
            phoneChatUi(state, "").messages.map { it.text },
        )

        release.complete(Unit)
        job.join()
        assertEquals(
            listOf("Older", "Hello", "Optimistic", "Answer"),
            phoneChatUi(state, "").messages.map { it.text },
        )
    }

    @Test
    fun loadOlderDuringStreamedTurnReplacesHistoryPartialWithoutDuplicate() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val older = Message("user", "Older", 0)
        val stored = Message("user", "Next", 10, id = "m1")
        val partial = Message("assistant", "Long ", 11, id = "a1")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            historyPageResult = {
                HistoryPage(listOf(older, hello, stored, partial), next = null, hasMore = false)
            },
        )
        val partialSeen = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            onAccepted(Message("user", text, 10, id = "m1"))
        }
        client.onProgress = { text, onPartial ->
            onPartial("Long ")
            runBlocking { finishGate.await() }
            Reply("Long done", Message("user", text, 10, id = "m1"), 20)
        }
        val state = ChatState(client, "ses_one", historyLimit = 1)
        state.load()
        val job = launch {
            state.send("Next") {
                if (state.partialAnswer == "Long ") partialSeen.complete(Unit)
            }
        }
        partialSeen.await()

        assertTrue(state.loadOlder())

        val duringTurn = phoneChatUi(state, "").messages
        assertEquals(
            listOf("Older", "Hello", "Next", "Long "),
            duringTurn.map { it.text },
        )
        assertEquals(1, duringTurn.count { it.text == "Long " })

        finishGate.complete(Unit)
        job.join()

        val finished = phoneChatUi(state, "").messages
        assertEquals(
            listOf("Older", "Hello", "Next", "Long done"),
            finished.map { it.text },
        )
        assertEquals(1, finished.count { it.role == "assistant" })
        assertEquals("a1", finished.last().id)
    }

    @Test
    fun loadOlderDuringInFlightSendBeforeAcceptanceKeepsSingleBubble() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val older = Message("user", "Older", 0)
        val stored = Message("user", "Optimistic", 10, id = "m1")
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            historyPageResult = {
                HistoryPage(listOf(older, hello, stored), next = null, hasMore = false)
            },
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            entered.complete(Unit)
            runBlocking { release.await() }
            onAccepted(Message("user", text.trim(), 10, id = "m1"))
        }
        client.sayResult = { Reply("Answer", Message("user", it, 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.send("Optimistic") }

        entered.await()
        assertEquals(
            MessageState.Sending,
            state.messages!!.single { it.role == "user" && it.state == MessageState.Sending }.state,
        )

        assertTrue(state.loadOlder())

        val userMessages = phoneChatUi(state, "").messages
        assertEquals(listOf("Older", "Hello", "Optimistic"), userMessages.map { it.text })
        assertEquals(1, userMessages.count { it.text == "Optimistic" })
        assertEquals(MessageState.Delivered, userMessages.last().state)

        release.complete(Unit)
        job.join()

        val finalMessages = phoneChatUi(state, "").messages
        assertEquals(
            listOf("Older", "Hello", "Optimistic", "Answer"),
            finalMessages.map { it.text },
        )
        assertEquals(1, finalMessages.count { it.text == "Optimistic" })
    }

    @Test
    fun reloadWithStrippedStoredTextDoesNotDuplicateAQueuedSend() = runBlocking {
        val earlier = Message("user", "Earlier", 1)
        val client = ChatFakeBridgeClient(historyResult = { listOf(earlier) })
        val acceptedGate = CompletableDeferred<Unit>()
        val queuedSeen = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            runBlocking { acceptedGate.await() }
            onAccepted(Message("user", text.trim(), 10, id = "m1"))
            runBlocking { release.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", it.trim(), 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch {
            state.send("Hello ") {
                val sent = phoneChatUi(state, "").messages.lastOrNull { it.text == "Hello" }
                if (sent?.state == MessageState.Queued) queuedSeen.complete(Unit)
            }
        }
        acceptedGate.complete(Unit)
        queuedSeen.await()
        assertEquals(listOf("Hello "), client.said)

        client.historyResult = {
            listOf(earlier, Message("user", "Hello", 10, id = "m1"))
        }
        state.load()

        val reloaded = phoneChatUi(state, "").messages
        assertEquals(listOf("Earlier", "Hello"), reloaded.map { it.text })
        assertEquals(MessageState.Delivered, reloaded.last().state)

        release.complete(Unit)
        job.join()
        assertEquals(
            listOf("Earlier", "Hello", "Answer"),
            phoneChatUi(state, "").messages.map { it.text },
        )
    }

    @Test
    fun reloadKeepsASendingBubbleWhenOnlyAnOlderMessageHasTheSameText() = runBlocking {
        val old = Message("user", "Hi", 1)
        val client = ChatFakeBridgeClient(historyResult = { listOf(old) })
        val entered = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        var accepted: ((Message) -> Unit)? = null
        client.onSayAccepted = { _, onAccepted ->
            accepted = onAccepted
            entered.complete(Unit)
            runBlocking { finishGate.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", "Hi", 10, id = "m1"), 20) }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.send("Hi") }
        entered.await()

        state.load()
        val sending = phoneChatUi(state, "").messages
        assertEquals(listOf("Hi", "Hi"), sending.map { it.text })
        assertEquals(MessageState.Sending, sending.last().state)
        assertEquals(1L, sending.first().time)

        client.historyResult = { listOf(old, Message("user", "Hi", 10, id = "m1")) }
        state.load()
        val reloaded = phoneChatUi(state, "").messages
        assertEquals(listOf("Hi", "Hi"), reloaded.map { it.text })
        assertTrue(reloaded.all { it.state == MessageState.Delivered })

        accepted?.invoke(Message("user", "Hi", 10, id = "m1"))
        finishGate.complete(Unit)
        job.join()
        assertEquals(
            listOf("Hi", "Hi", "Answer"),
            phoneChatUi(state, "").messages.map { it.text },
        )
    }

    @Test
    fun reloadDoesNotDuplicateSendingBubbleWhenHistoryWasEmpty() = runBlocking {
        val client = ChatFakeBridgeClient(historyResult = { emptyList() })
        val entered = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        client.onSayAccepted = { _, _ ->
            entered.complete(Unit)
            runBlocking { finishGate.await() }
        }
        client.sayResult = { Reply("Answer", Message("user", "Hi", 100, id = "m1"), 200) }
        val state = ChatState(client, "ses_one")
        state.load()
        val job = launch { state.send("Hi") }
        entered.await()

        // Bridge stored the message before onAccepted was processed; history was empty before.
        client.historyResult = { listOf(Message("user", "Hi", 100, id = "m1")) }
        state.load()

        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hi"), messages.map { it.text })
        assertEquals(MessageState.Delivered, messages.single().state)

        finishGate.complete(Unit)
        job.join()
    }

    @Test
    fun reloadDropsAFailedOptimisticMessageTheBridgeNeverAccepted() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            sayResult = { throw BridgeResponseException(503, "Send failed") },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Please retry this")

        val failed = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Please retry this"), failed.map { it.text })
        assertEquals(MessageState.Failed, failed.last().state)

        state.load()

        assertEquals(
            listOf("Hello"),
            phoneChatUi(state, "").messages.map { it.text },
        )
    }

    @Test
    fun pollFailureAfterAcceptedSendKeepsQueuedBubbleAndDoesNotRestoreComposer() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val client = ChatFakeBridgeClient(historyResult = { listOf(hello) })
        client.onSayAccepted = { text, onAccepted ->
            onAccepted(Message("user", text.trim(), 10, id = "m1"))
        }
        client.sayResult = { throw BridgeResponseException(502, "turn poll failed") }
        val state = ChatState(client, "ses_one")
        state.load()

        val handled = state.send("Accepted but not answered")

        assertTrue(handled)
        assertFalse(state.waiting)
        assertEquals("turn poll failed", state.error)
        assertFalse(state.unreachable)
        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Accepted but not answered"), messages.map { it.text })
        assertEquals(MessageState.Queued, messages.last().state)
        assertEquals("m1", state.messages!!.last().id)
    }

    @Test
    fun acceptedSendStaysAcceptedWhenHistoryReconcilesBeforePollFailure() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val stored = Message("user", "Accepted", 10, id = "m1")
        val client = ChatFakeBridgeClient(historyResult = { listOf(hello) })
        val queuedSeen = CompletableDeferred<Unit>()
        val pollGate = CompletableDeferred<Unit>()
        client.onSayAccepted = { text, onAccepted ->
            onAccepted(Message("user", text.trim(), 10, id = "m1"))
            runBlocking { pollGate.await() }
        }
        client.sayResult = { throw BridgeResponseException(502, "turn poll failed") }
        val state = ChatState(client, "ses_one")
        state.load()
        var handled = false
        val job = launch {
            handled = state.send("Accepted") {
                val queued = state.messages.orEmpty()
                    .any { it.localId != null && it.state == MessageState.Queued }
                if (queued) queuedSeen.complete(Unit)
            }
        }
        queuedSeen.await()

        client.historyResult = { listOf(hello, stored) }
        state.load()
        assertTrue(state.messages!!.none { it.localId != null })

        pollGate.complete(Unit)
        job.join()

        assertTrue(handled)
        assertEquals("turn poll failed", state.error)
        val messages = phoneChatUi(state, "").messages
        assertEquals(listOf("Hello", "Accepted"), messages.map { it.text })
        assertEquals(MessageState.Delivered, messages.last().state)
    }

    @Test
    fun repeatedIdenticalSendsWithReusedTimestampsKeepBothTurns() = runBlocking {
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { Reply("Done", Message("user", "Repeat", 10), 20) },
        )
        val state = ChatState(client, "ses_one")
        state.load()

        assertTrue(state.send("Repeat"))
        assertTrue(state.send("Repeat"))

        assertEquals(
            listOf("Hello", "Repeat", "Done", "Repeat", "Done"),
            state.messages!!.map { it.text },
        )
        assertEquals(
            listOf(1L, 10L, 20L, 10L, 20L),
            state.messages!!.map { it.time },
        )
    }

    @Test
    fun acceptedQueuedOrphanSurvivesASubsequentSendAndHistoryReconciliation() = runBlocking {
        val hello = Message("user", "Hello", 1)
        var attempts = 0
        val client = ChatFakeBridgeClient(historyResult = { listOf(hello) })
        client.onSayAccepted = { text, onAccepted ->
            val trimmed = text.trim()
            if (attempts == 0) onAccepted(Message("user", trimmed, 10, id = "m1"))
            else onAccepted(Message("user", trimmed, 20, id = "m2"))
        }
        client.sayResult = { text ->
            attempts++
            if (attempts == 1) {
                throw BridgeResponseException(502, "turn poll failed")
            }
            Reply("Answer B", Message("user", text.trim(), 20, id = "m2"), 30)
        }
        val state = ChatState(client, "ses_one")
        state.load()

        val first = state.send("Message A")

        assertTrue(first)
        assertEquals(MessageState.Queued, state.messages!!.last().state)
        assertEquals("m1", state.messages!!.last().id)

        val second = state.send("Message B")

        assertTrue(second)
        val messages = state.messages!!
        assertEquals(
            listOf("Hello", "Message A", "Message B", "Answer B"),
            messages.map { it.text },
        )
        assertEquals(MessageState.Queued, messages.first { it.id == "m1" }.state)
        assertEquals(MessageState.Delivered, messages.first { it.id == "m2" }.state)
        assertEquals(MessageState.Delivered, messages.last().state)

        // History reconciliation replaces the queued orphan once the bridge reports it.
        client.historyResult = {
            listOf(
                hello,
                Message("user", "Message A", 10, id = "m1"),
                Message("user", "Message B", 20, id = "m2"),
                Message("assistant", "Answer A", 11),
                Message("assistant", "Answer B", 30),
            )
        }
        state.load()

        val reconciled = state.messages!!
        assertEquals(
            listOf("Hello", "Message A", "Message B", "Answer A", "Answer B"),
            reconciled.map { it.text },
        )
        assertTrue(reconciled.none { it.state == MessageState.Queued })
        assertEquals(1, reconciled.count { it.id == "m1" })
    }

    @Test
    fun loadOlderKeepsAQueuedOrphanInPlaceBeforeACompletedTurn() = runBlocking {
        val hello = Message("user", "Hello", 1)
        val older = Message("user", "Older", 0)
        var attempts = 0
        val client = ChatFakeBridgeClient(
            historyResult = { listOf(hello) },
            historyPageResult = {
                HistoryPage(listOf(older, hello), next = null, hasMore = false)
            },
        )
        client.onSayAccepted = { text, onAccepted ->
            val trimmed = text.trim()
            if (attempts == 0) onAccepted(Message("user", trimmed, 10, id = "m1"))
            else onAccepted(Message("user", trimmed, 20, id = "m2"))
        }
        client.sayResult = { text ->
            attempts++
            if (attempts == 1) {
                throw BridgeResponseException(502, "turn poll failed")
            }
            Reply("Answer B", Message("user", text.trim(), 20, id = "m2"), 30)
        }
        val state = ChatState(client, "ses_one")
        state.load()

        state.send("Message A")
        state.send("Message B")
        assertEquals(
            listOf("Hello", "Message A", "Message B", "Answer B"),
            state.messages!!.map { it.text },
        )

        assertTrue(state.loadOlder())

        val messages = state.messages!!
        assertEquals(
            listOf("Older", "Hello", "Message A", "Message B", "Answer B"),
            messages.map { it.text },
        )
        assertEquals(MessageState.Queued, messages.first { it.id == "m1" }.state)
        assertEquals(MessageState.Delivered, messages.first { it.id == "m2" }.state)
    }

    @Test
    fun concurrentSendsCompletingOnSeveralThreadsKeepEveryBubbleAndAnswer() =
        runBlocking(Dispatchers.Default) {
            val allStarted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gate = Mutex()
            var started = 0
            val client = ChatFakeBridgeClient(
                historyResult = { emptyList<Message>() },
                sayResult = { text ->
                    runBlocking {
                        gate.withLock {
                            started++
                            if (started == 5) allStarted.complete(Unit)
                        }
                        withTimeout(5_000) { release.await() }
                    }
                    Reply("Answer $text", Message("user", text, 10), 20)
                },
            )
            val state = ChatState(client, "ses_one")
            state.load()
            val sends = (1..5).map { index ->
                launch { state.send("msg$index") }
            }
            withTimeout(5_000) { allStarted.await() }
            release.complete(Unit)
            sends.joinAll()

            val messages = state.messages!!
            assertEquals(
                (1..5).map { "msg$it" }.toSet(),
                messages.filter { it.role == "user" && it.text.startsWith("msg") }
                    .map { it.text }
                    .toSet(),
            )
            assertEquals(
                (1..5).map { "Answer msg$it" }.toSet(),
                messages.filter { it.role == "assistant" }.map { it.text }.toSet(),
            )
            assertEquals(5, messages.count { it.role == "user" })
            assertFalse(state.waiting)
        }
}
