package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private class SessionsFlowFakeClient(
    private val sessionsResult: () -> List<Session> = { emptyList() },
    private val createResult: (String?, String?) -> String = { _, _ -> "ses_new" },
    private val deleteResult: (String) -> Boolean = { true },
) : BridgeClient {
    val createdChannels = mutableListOf<Pair<String?, String?>>()
    val deleted = mutableListOf<String>()
    private var fetchCalls = 0

    override fun sessions(limit: Int): List<Session> = sessionsResult()

    override fun sessionsWithMessages(limit: Int, historyLimit: Int): List<Session> {
        fetchCalls++
        return sessionsResult()
    }

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String {
        createdChannels += channel to device
        return createResult(channel, device)
    }

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean {
        deleted += sessionId
        return deleteResult(sessionId)
    }
}

private suspend fun awaitUntil(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class SessionsFlowTest {
    private val existing = Session("ses_one", "Nightly run")

    @Test
    fun emptyLoadCreatesOnceWithChannelAndDevice() = runBlocking {
        val created = CompletableDeferred<Session>()
        val fake = SessionsFlowFakeClient(
            sessionsResult = { emptyList() },
            createResult = { _, _ -> "ses_new" },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "notebook",
            device = "desktop",
            scope = this,
            onState = {},
            onOpen = { created.complete(it) },
        )

        flow.load()
        awaitUntil { flow.state.loaded && flow.state.sessions == emptyList<Session>() }
        assertTrue(flow.state.createDirectly)

        flow.create()
        flow.create()
        val opened = withTimeout(5_000) { created.await() }

        assertEquals("ses_new", opened.id)
        assertEquals(listOf<Pair<String?, String?>>("notebook" to "desktop"), fake.createdChannels)
        assertEquals(listOf("ses_new"), flow.state.sessions!!.map { it.id })
    }

    @Test
    fun deleteWaitsForConfirmationAndReloads() = runBlocking {
        var fetch = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = { if (fetch++ == 0) listOf(existing) else emptyList() },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(fake, channel = "phone", scope = this)

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }

        flow.requestDelete("ses_one")
        assertEquals("ses_one", flow.state.pendingDeleteId)
        flow.cancelDelete()
        assertNull(flow.state.pendingDeleteId)
        assertTrue(fake.deleted.isEmpty())

        flow.requestDelete("ses_one")
        flow.confirmDelete()
        awaitUntil {
            flow.state.sessions == emptyList<Session>() &&
                flow.state.loaded &&
                !flow.state.loading &&
                flow.state.deletingSessionId == null
        }

        assertEquals(listOf("ses_one"), fake.deleted)
        assertTrue(flow.state.createDirectly)
        assertFalse(flow.state.refreshing)
    }

    @Test
    fun pullRefreshFlagIsSetOnlyForAPullAndClearsOnCompletion() = runBlocking {
        val pullStarted = CompletableDeferred<Unit>()
        val releasePull = CompletableDeferred<Unit>()
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                if (calls++ == 2) {
                    pullStarted.complete(Unit)
                    runBlocking { releasePull.await() }
                }
                listOf(existing)
            },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(fake, channel = "phone", scope = this)

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        assertFalse(flow.state.refreshing)

        flow.load()
        awaitUntil { !flow.state.loading }
        assertFalse(flow.state.refreshing)

        flow.load(fromPull = true)
        withTimeout(5_000) { pullStarted.await() }
        assertTrue(flow.state.refreshing)
        releasePull.complete(Unit)
        awaitUntil { !flow.state.loading }
        assertFalse(flow.state.refreshing)
    }

    @Test
    fun queuedPullKeepsRefreshingUntilTheReloadFinishes() = runBlocking {
        val inFlightStarted = CompletableDeferred<Unit>()
        val releaseInFlight = CompletableDeferred<Unit>()
        val pullStarted = CompletableDeferred<Unit>()
        val releasePull = CompletableDeferred<Unit>()
        val refreshed = Session("ses_refreshed", "Refreshed")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    1 -> {
                        inFlightStarted.complete(Unit)
                        runBlocking { releaseInFlight.await() }
                        listOf(Session("ses_stale", "Stale"))
                    }
                    2 -> {
                        pullStarted.complete(Unit)
                        runBlocking { releasePull.await() }
                        listOf(refreshed)
                    }
                    else -> listOf(existing)
                }
            },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(fake, channel = "phone", scope = this)

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }

        flow.load()
        withTimeout(5_000) { inFlightStarted.await() }
        flow.load(fromPull = true)
        assertTrue(flow.state.refreshing)

        releaseInFlight.complete(Unit)
        withTimeout(5_000) { pullStarted.await() }
        assertTrue(flow.state.refreshing)

        releasePull.complete(Unit)
        awaitUntil { flow.state.sessions == listOf(refreshed) && !flow.state.loading }
        assertFalse(flow.state.refreshing)
    }

    @Test
    fun reloadRequestedDuringAFetchDiscardsTheStaleResponse() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val fresh = Session("ses_fresh", "Fresh")
        val first = Session("ses_one", "Nightly run")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    0 -> listOf(first)
                    1 -> {
                        staleStarted.complete(Unit)
                        runBlocking { releaseStale.await() }
                        listOf(Session("ses_deleted", "Deleted"))
                    }
                    else -> listOf(fresh)
                }
            },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(fake, channel = "notebook", device = "desktop", scope = this)

        flow.load()
        awaitUntil { flow.state.sessions == listOf(first) && !flow.state.loading }

        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.load()
        releaseStale.complete(Unit)

        awaitUntil { flow.state.sessions == listOf(fresh) && !flow.state.loading }
        assertFalse(flow.state.sessions!!.any { it.id == "ses_deleted" })
    }

    @Test
    fun unreachableDeleteKeepsTheListAndSetsTheFlag() = runBlocking {
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(existing) },
            deleteResult = { throw IllegalStateException("Bridge down") },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(fake, channel = "phone", scope = this)

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        flow.requestDelete("ses_one")
        flow.confirmDelete()
        awaitUntil {
            flow.state.deletingSessionId == null &&
                flow.state.unreachable &&
                flow.state.sessions == listOf(existing)
        }

        assertEquals(listOf(existing), flow.state.sessions)
        assertTrue(flow.state.unreachable)
        assertNull(flow.state.deleteError)
    }
}
