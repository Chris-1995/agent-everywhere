package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private class AddExistingFakeClient(
    private val pages: (Int, Int, Int) -> List<Session> = { _, _, _ -> emptyList() },
) : BridgeClient {
    val calls = mutableListOf<Triple<Int, Int, Int>>()

    override fun serverSessions(limit: Int, offset: Int, historyLimit: Int): List<Session> {
        calls += Triple(limit, offset, historyLimit)
        return pages(limit, offset, historyLimit)
    }

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = ""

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

    override fun deleteSession(sessionId: String): Boolean = true
}

private suspend fun awaitAddExisting(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class AddExistingTest {
    private fun session(index: Int, updated: Long = 1_000L - index) = Session(
        id = "ses_$index",
        title = "Session $index",
        updated = updated,
        kind = SessionKind.WORK,
        pages = listOf(SessionPage("https://example.test/page/$index")),
    )

    @Test
    fun titleFilterIsCaseInsensitiveAndTrims() {
        val sessions = listOf(session(1), session(2).copy(title = "Garden plan"))

        assertEquals(
            listOf("ses_2"),
            filterSessionsByTitle(sessions, "  GARDEN ").map { it.id },
        )
        assertEquals(sessions, filterSessionsByTitle(sessions, "  "))
    }

    @Test
    fun firstPageLoadsTwentyNewestFirstAndScrollLoadsTheNextPage() = runBlocking {
        val all = (0 until 25).map { session(it) }
        val client = AddExistingFakeClient { _, offset, _ ->
            all.drop(offset).take(20)
        }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }

        assertEquals(20, flow.state.sessions.size)
        assertEquals("ses_0", flow.state.sessions.first().id)
        assertEquals("ses_19", flow.state.sessions.last().id)
        assertTrue(flow.state.hasMore)
        assertEquals(listOf(Triple(20, 0, 1)), client.calls)

        flow.loadMore()
        awaitAddExisting { !flow.state.loadingMore && flow.state.sessions.size == 25 }

        assertEquals(Triple(20, 20, 1), client.calls[1])
        assertEquals("ses_24", flow.state.sessions.last().id)
        assertFalse(flow.state.hasMore)
        assertEquals(
            listOf("ses_0", "ses_1", "ses_19", "ses_20", "ses_24"),
            listOf(0, 1, 19, 20, 24).map { flow.state.sessions[it].id },
        )
    }

    @Test
    fun sessionsKeepPreviewKindUpdatedTimeAndPages() = runBlocking {
        val message = Message("assistant", "Latest answer", 42)
        val server = Session(
            id = "ses_one",
            title = "Server chat",
            messages = listOf(message),
            kind = SessionKind.FACTORY,
            updated = 1234,
            pages = listOf(SessionPage("https://example.test/page", "Review", 1234)),
        )
        val client = AddExistingFakeClient { _, _, _ -> listOf(server) }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }

        val loaded = flow.state.sessions.single()
        assertEquals(server, loaded)
        assertEquals(listOf(message), loaded.messages)
        assertEquals(1234L, loaded.updated)
        assertTrue(loaded.hasLavishPage)
        assertFalse(flow.state.hasMore)
    }

    @Test
    fun loadErrorShowsRetryAndRetryLoadsTheFirstPage() = runBlocking {
        var attempt = 0
        val client = AddExistingFakeClient { _, _, _ ->
            if (attempt++ == 0) throw IllegalStateException("Bridge down")
            listOf(session(1))
        }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }

        assertEquals("Bridge down", flow.state.error)
        assertTrue(flow.state.sessions.isEmpty())

        flow.retry()
        awaitAddExisting { flow.state.error == null && flow.state.sessions.size == 1 }

        assertNull(flow.state.error)
        assertEquals("ses_1", flow.state.sessions.single().id)
        assertEquals(2, client.calls.size)
    }

    @Test
    fun loadMoreErrorKeepsRowsAndRetryLoadsTheNextPage() = runBlocking {
        val all = (0 until 21).map { session(it) }
        var failNext = false
        val client = AddExistingFakeClient { _, offset, _ ->
            if (offset > 0 && failNext) {
                failNext = false
                throw IllegalStateException("Slow bridge")
            }
            all.drop(offset).take(20)
        }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && flow.state.sessions.size == 20 }
        failNext = true
        flow.loadMore()
        awaitAddExisting { flow.state.error == "Slow bridge" && !flow.state.loadingMore }

        assertEquals(20, flow.state.sessions.size)
        assertEquals("Slow bridge", flow.state.error)

        flow.retry()
        awaitAddExisting { flow.state.error == null && flow.state.sessions.size == 21 }

        assertEquals("ses_20", flow.state.sessions.last().id)
        assertFalse(flow.state.hasMore)
        assertEquals(listOf(0, 20, 20), client.calls.map { it.second })
    }

    @Test
    fun searchFetchesLaterPagesUntilMatchIsFound() = runBlocking {
        val all = (0 until 25).map { session(it) }
        val client = AddExistingFakeClient { _, offset, _ -> all.drop(offset).take(20) }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }
        assertEquals(20, flow.state.sessions.size)

        flow.setQuery("Session 24")
        awaitAddExisting { !flow.state.hasMore && !flow.state.loadingMore }

        assertEquals(25, flow.state.sessions.size)
        assertEquals(listOf("ses_24"), flow.state.visibleSessions.map { it.id })
        assertFalse(flow.state.empty)
    }

    @Test
    fun searchOnlyReportsEmptyAfterAllPagesAreLoaded() = runBlocking {
        val all = (0 until 25).map { session(it) }
        val client = AddExistingFakeClient { _, offset, _ -> all.drop(offset).take(20) }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }

        flow.setQuery("nothing")
        assertFalse(flow.state.empty)
        awaitAddExisting { !flow.state.hasMore && !flow.state.loadingMore }

        assertTrue(flow.state.visibleSessions.isEmpty())
        assertTrue(flow.state.empty)
    }

    @Test
    fun queryUpdatesVisibleSessionsAndEmptyState() = runBlocking {
        val client = AddExistingFakeClient { _, _, _ ->
            listOf(session(1).copy(title = "Garden"), session(2).copy(title = "Work"))
        }
        lateinit var flow: AddExistingFlow
        flow = AddExistingFlow(client = client, scope = this)

        flow.load()
        awaitAddExisting { flow.state.loaded && !flow.state.loading }

        flow.setQuery("gard")
        assertEquals(listOf("ses_1"), flow.state.visibleSessions.map { it.id })
        assertFalse(flow.state.empty)

        flow.setQuery("nothing")
        assertTrue(flow.state.visibleSessions.isEmpty())
        assertTrue(flow.state.empty)
    }

    @Test
    fun transportFailureIsUnreachableWhileHttpErrorIsNot() = runBlocking {
        val transport = AddExistingFakeClient { _, _, _ -> throw IllegalStateException("timeout") }
        lateinit var failed: AddExistingFlow
        failed = AddExistingFlow(client = transport, scope = this)

        failed.load()
        awaitAddExisting { failed.state.loaded && !failed.state.loading }

        assertEquals("timeout", failed.state.error)
        assertTrue(failed.state.unreachable)

        val http = AddExistingFakeClient { _, _, _ ->
            throw BridgeResponseException(500, "model unavailable")
        }
        lateinit var reachable: AddExistingFlow
        reachable = AddExistingFlow(client = http, scope = this)

        reachable.load()
        awaitAddExisting { reachable.state.loaded && !reachable.state.loading }

        assertEquals("model unavailable", reachable.state.error)
        assertFalse(reachable.state.unreachable)
    }
}
