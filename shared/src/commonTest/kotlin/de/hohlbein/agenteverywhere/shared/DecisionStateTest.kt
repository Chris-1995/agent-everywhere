package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

private val testCard = DecisionCard(
    title = "Nightly run",
    subtitle = "Yesterday",
    questions = listOf(
        DecisionQuestion(
            id = "q1",
            label = "Which run?",
            recommended = "a",
            options = listOf(
                DecisionOption("a", "Last night", "00:30"),
                DecisionOption("b", "Previous"),
            ),
        ),
        DecisionQuestion(
            id = "q2",
            label = "Keep the log?",
            options = listOf(
                DecisionOption("keep", "Keep"),
                DecisionOption("drop", "Drop"),
            ),
        ),
    ),
)

private class DecisionFakeClient(
    var cardResult: () -> DecisionCard? = { testCard },
    var decisionResult: (String, String, Boolean) -> DecisionCard? = { _, _, _ -> testCard },
) : BridgeClient {
    val decisions = mutableListOf<List<Any>>()

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = cardResult()

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? {
        decisions += listOf(sessionId, questionId, optionId, end)
        return decisionResult(questionId, optionId, end)
    }

    override fun deleteSession(sessionId: String): Boolean = true
}

class DecisionStateTest {
    @Test
    fun loadsTheCard() = runBlocking {
        val state = DecisionState(DecisionFakeClient(), "ses_x")
        assertTrue(state.loading)

        state.load()

        assertFalse(state.loading)
        assertFalse(state.closed)
        assertEquals(testCard, state.card)
        assertNull(state.error)
        assertFalse(state.unreachable)
        assertTrue(state.loaded)
    }

    @Test
    fun loadTransportErrorMarksBridgeUnreachable() = runBlocking {
        val client = DecisionFakeClient(
            cardResult = { throw IllegalStateException("Bridge down") },
        )
        val state = DecisionState(client, "ses_x")

        state.load()

        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertFalse(state.loaded)
        assertFalse(state.loading)
    }

    @Test
    fun loadHttpErrorKeepsBridgeReachable() = runBlocking {
        val client = DecisionFakeClient(
            cardResult = { throw BridgeResponseException(409, "card busy") },
        )
        val state = DecisionState(client, "ses_x")

        state.load()

        assertEquals("card busy", state.error)
        assertFalse(state.unreachable)
        assertFalse(state.loaded)
        assertFalse(state.loading)
    }

    @Test
    fun missingCardCloses() = runBlocking {
        val state = DecisionState(DecisionFakeClient(cardResult = { null }), "ses_x")

        state.load()

        assertTrue(state.closed)
    }

    @Test
    fun selectingAnOptionPostsItWithoutEndAndHidesTheQuestion() = runBlocking {
        val client = DecisionFakeClient(
            decisionResult = { questionId, optionId, _ ->
                testCard.copy(answers = mapOf(questionId to optionId))
            },
        )
        val state = DecisionState(client, "ses_x")
        state.load()

        state.select("q1", "a")

        assertEquals(listOf(listOf<Any>("ses_x", "q1", "a", false)), client.decisions)
        assertEquals(mapOf("q1" to "a"), state.card!!.answers)
        assertEquals("q1" to "a", state.currentAnswer)
        assertTrue(state.canEnd)
    }

    @Test
    fun alreadyAnsweredQuestionIsNotSentAgain() = runBlocking {
        val answered = testCard.copy(answers = mapOf("q1" to "a"))
        val client = DecisionFakeClient(cardResult = { answered })
        val state = DecisionState(client, "ses_x")
        state.load()

        state.select("q1", "b")

        assertEquals(emptyList<List<Any>>(), client.decisions)
    }

    @Test
    fun sendAndEndPostsCurrentAnswerWithEndAndCloses() = runBlocking {
        val answers = mutableMapOf<String, String>()
        val client = DecisionFakeClient(
            decisionResult = { questionId, optionId, end ->
                answers[questionId] = optionId
                testCard.copy(answers = answers.toMap(), closed = end)
            },
        )
        val state = DecisionState(client, "ses_x")
        state.load()
        state.select("q1", "a")
        state.select("q2", "keep")

        state.sendAndEnd()

        assertEquals(
            listOf(
                listOf<Any>("ses_x", "q1", "a", false),
                listOf<Any>("ses_x", "q2", "keep", false),
                listOf<Any>("ses_x", "q2", "keep", true),
            ),
            client.decisions,
        )
        assertTrue(state.closed)
        assertFalse(state.sending)
    }

    @Test
    fun closedDuringSendCloses() = runBlocking {
        val client = DecisionFakeClient(decisionResult = { _, _, _ -> null })
        val state = DecisionState(client, "ses_x")
        state.load()

        state.select("q1", "a")

        assertTrue(state.closed)
    }

    @Test
    fun reloadAfterFailedSelectionClearsStaleUnreachable() = runBlocking {
        val client = DecisionFakeClient(
            cardResult = { testCard },
            decisionResult = { _, _, _ -> throw IllegalStateException("Bridge down") },
        )
        val state = DecisionState(client, "ses_x")
        state.load()
        state.select("q1", "a")
        assertTrue(state.loaded)
        assertTrue(state.unreachable)

        assertTrue(shouldReloadOnVpnReconnect(true, state.loaded, state.unreachable))
        state.load()

        assertFalse(state.unreachable)
        assertTrue(state.loaded)
        assertEquals(testCard, state.card)
    }

    @Test
    fun failureShowsErrorAndKeepsCard() = runBlocking {
        val client = DecisionFakeClient(
            decisionResult = { _, _, _ -> throw IllegalStateException("Bridge down") },
        )
        val state = DecisionState(client, "ses_x")
        state.load()

        state.select("q1", "a")

        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertFalse(state.sending)
        assertFalse(state.closed)
        assertNull(state.card!!.answers["q1"])
    }
}
