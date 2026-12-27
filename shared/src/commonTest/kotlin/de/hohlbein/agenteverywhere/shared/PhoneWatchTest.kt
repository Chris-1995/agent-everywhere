package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class WatchFakeClient : BridgeClient {
    val pending = mutableMapOf<String, PendingTurn?>()
    val histories = mutableMapOf<String, List<Message>>()
    var pendingCalls = 0
    var pendingFailure: Throwable? = null
    var historyFailure: Throwable? = null

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> {
        historyFailure?.let { throw it }
        return histories[sessionId].orEmpty()
    }

    override fun pendingTurn(sessionId: String): PendingTurn? {
        pendingCalls++
        pendingFailure?.let { throw it }
        return pending[sessionId]
    }

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text, 0L), 0L)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean = true
}

class PhoneWatchTest {
    @Test
    fun finishedAnswerIsReportedOnce() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1", title = "One")
        client.pending["s1"] = PendingTurn()
        client.histories["s1"] = listOf(Message("assistant", "Old answer", 100L))
        var now = 1_000L
        val watcher = PhoneWatcher(client, timeoutMs = 5_000L) { now }
        val answers = mutableListOf<String>()

        val pendingState = watcher.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer.text },
        )
        assertEquals(setOf("s1"), pendingState.pending)
        assertTrue(answers.isEmpty())

        client.pending.remove("s1")
        client.histories["s1"] = listOf(
            Message("assistant", "Old answer", 100L),
            Message("assistant", "New answer", 200L),
        )
        now += 1_000L
        val doneState = watcher.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer.text },
        )
        assertEquals(listOf("New answer"), answers)
        assertTrue(doneState.pending.isEmpty())

        watcher.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer.text },
        )
        assertEquals(listOf("New answer"), answers)
    }

    @Test
    fun turnFinishingBetweenTwoIdlePollsIsReportedOnce() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1", title = "One")
        client.histories["s1"] = listOf(Message("assistant", "Old answer", 100L))
        val watcher = PhoneWatcher(client)
        val answers = mutableListOf<String>()
        val onAnswer = { _: WatchSession, answer: Message -> answers += answer.text }

        // No pending turn is ever observed: the turn starts and ends between polls.
        watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        client.histories["s1"] = listOf(
            Message("assistant", "Old answer", 100L),
            Message("assistant", "Short answer", 150L),
        )
        watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        assertEquals(listOf("Short answer"), answers)

        watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        assertEquals(listOf("Short answer"), answers)
    }

    @Test
    fun restoredPendingTurnStillReportsAfterRestart() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1", title = "One")
        client.pending["s1"] = PendingTurn()
        var now = 1_000L
        val watcher = PhoneWatcher(client, timeoutMs = 5_000L) { now }
        watcher.step(listOf(session), vpnConnected = true)

        val restored = PhoneWatcher(client, timeoutMs = 5_000L) { now + 500L }
        restored.restore(watcher.snapshot)
        client.pending.remove("s1")
        client.histories["s1"] = listOf(Message("assistant", "New", 200L))
        val answers = mutableListOf<String>()
        restored.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer.text },
        )
        assertEquals(listOf("New"), answers)

        val again = PhoneWatcher(client, timeoutMs = 5_000L) { now + 2_000L }
        again.restore(restored.snapshot)
        again.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer.text },
        )
        assertEquals(listOf("New"), answers)
    }

    @Test
    fun failedTurnKeepsPreviousAnswerUnnotified() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1")
        client.pending["s1"] = PendingTurn()
        client.histories["s1"] = listOf(Message("assistant", "Old answer", 100L))
        val watcher = PhoneWatcher(client)
        watcher.step(listOf(session), vpnConnected = true)
        client.pending.remove("s1")
        val answers = mutableListOf<Message>()
        watcher.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer },
        )
        assertTrue(answers.isEmpty())
    }

    @Test
    fun failedTurnWithUserPreviewKeepsPreviousAnswerUnnotified() {
        val client = WatchFakeClient()
        // The local list preview is the user's message while a turn has no answer yet.
        val session = WatchSession(id = "s1")
        client.pending["s1"] = PendingTurn()
        client.histories["s1"] = listOf(Message("assistant", "Old answer", 100L))
        val watcher = PhoneWatcher(client)
        watcher.step(listOf(session), vpnConnected = true)
        client.pending.remove("s1")
        val answers = mutableListOf<Message>()
        watcher.step(
            listOf(session),
            vpnConnected = true,
            onAnswer = { _, answer -> answers += answer },
        )
        assertTrue(answers.isEmpty())
    }

    @Test
    fun transientHistoryFailureKeepsPendingTurnForNextPoll() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1")
        client.pending["s1"] = PendingTurn()
        client.histories["s1"] = listOf(Message("assistant", "Old answer", 100L))
        var now = 1_000L
        val watcher = PhoneWatcher(client, timeoutMs = 5_000L) { now }
        val answers = mutableListOf<String>()
        val onAnswer = { _: WatchSession, answer: Message -> answers += answer.text }

        watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        client.pending.remove("s1")
        client.historyFailure = BridgeResponseException(502, "bad gateway")
        now += 1_000L
        val failed = watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        assertEquals(setOf("s1"), failed.pending)
        assertTrue(answers.isEmpty())

        client.historyFailure = null
        client.histories["s1"] = listOf(
            Message("assistant", "Old answer", 100L),
            Message("assistant", "New answer", 200L),
        )
        now += 1_000L
        val done = watcher.step(listOf(session), vpnConnected = true, onAnswer = onAnswer)
        assertEquals(listOf("New answer"), answers)
        assertTrue(done.pending.isEmpty())
    }

    @Test
    fun unansweredTurnIsReportedOnceAfterTimeout() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1")
        client.pending["s1"] = PendingTurn()
        var now = 1_000L
        val watcher = PhoneWatcher(client, timeoutMs = 5_000L) { now }
        val timeouts = mutableListOf<String>()

        watcher.step(listOf(session), vpnConnected = true)
        watcher.step(listOf(session), vpnConnected = true, onTimeout = { timeouts += it.id })
        assertTrue(timeouts.isEmpty())

        now += 5_000L
        val state = watcher.step(
            listOf(session),
            vpnConnected = true,
            onTimeout = { timeouts += it.id },
        )
        assertEquals(listOf("s1"), timeouts)
        assertEquals(setOf("s1"), state.timedOut)
        assertTrue(watchStatusText(state).contains("No answer after 5 minutes"))

        now += 5_000L
        watcher.step(listOf(session), vpnConnected = true, onTimeout = { timeouts += it.id })
        assertEquals(listOf("s1"), timeouts)
    }

    @Test
    fun unreachableBridgeAndMissingVpnAreVisibleStates() {
        val client = WatchFakeClient()
        val session = WatchSession(id = "s1")
        val watcher = PhoneWatcher(client)
        val vpnOff = watcher.step(listOf(session), vpnConnected = false)
        assertEquals(WatchConnection.VPN_OFFLINE, vpnOff.connection)
        assertEquals(0, client.pendingCalls)
        assertEquals("VPN offline", watchStatusText(vpnOff))

        client.pendingFailure = IllegalStateException("offline")
        val bridgeOff = watcher.step(listOf(session), vpnConnected = true)
        assertEquals(WatchConnection.BRIDGE_OFFLINE, bridgeOff.connection)
        assertEquals("Bridge unreachable", watchStatusText(bridgeOff))
        assertFalse(bridgeOff.connection == WatchConnection.WATCHING)
    }
}
