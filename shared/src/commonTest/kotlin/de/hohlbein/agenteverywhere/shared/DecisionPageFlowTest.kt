package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private val flowCard = DecisionCard(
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
    ),
)

private class DecisionFlowFakeClient(
    private val cardResult: () -> DecisionCard? = { flowCard },
    private val decisionResult: (String, String, Boolean) -> DecisionCard? = { _, _, _ -> flowCard },
) : BridgeClient {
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
    ): DecisionCard? = decisionResult(questionId, optionId, end)

    override fun deleteSession(sessionId: String): Boolean = true
}

private suspend fun awaitDecisionUntil(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class DecisionPageFlowTest {
    @Test
    fun loadsTheCardAndMarksLoaded() = runBlocking {
        val flow = DecisionPageFlow(
            client = DecisionFlowFakeClient(),
            sessionId = "ses_x",
            scope = this,
        )

        flow.load()
        awaitDecisionUntil { !flow.loading && flow.state is DecisionPageState.Open }

        assertTrue(flow.loaded)
        assertFalse(flow.unreachable)
        val open = assertIs<DecisionPageState.Open>(flow.state)
        assertEquals("Nightly run", open.card.title)
    }

    @Test
    fun transportLoadFailureMarksUnreachableWithoutAMessage() = runBlocking {
        val flow = DecisionPageFlow(
            client = DecisionFlowFakeClient(
                cardResult = { throw IllegalStateException("Bridge down") },
            ),
            sessionId = "ses_x",
            scope = this,
        )

        flow.load()
        awaitDecisionUntil { !flow.loading && flow.unreachable }

        val failed = assertIs<DecisionPageState.Failed>(flow.state)
        assertEquals("", failed.message)
        assertFalse(flow.loaded)
    }

    @Test
    fun httpLoadFailureKeepsTheBridgeReachable() = runBlocking {
        val flow = DecisionPageFlow(
            client = DecisionFlowFakeClient(
                cardResult = { throw BridgeResponseException(502, "card unavailable") },
            ),
            sessionId = "ses_x",
            scope = this,
        )

        flow.load()
        awaitDecisionUntil { !flow.loading && flow.state is DecisionPageState.Failed }

        assertFalse(flow.unreachable)
        val failed = assertIs<DecisionPageState.Failed>(flow.state)
        assertEquals("Could not load the card", failed.message)
    }

    @Test
    fun transportSendFailureClearsSendingAndKeepsTheSelection() = runBlocking {
        val flow = DecisionPageFlow(
            client = DecisionFlowFakeClient(
                decisionResult = { _, _, _ -> throw IllegalStateException("Bridge down") },
            ),
            sessionId = "ses_x",
            scope = this,
        )

        flow.load()
        awaitDecisionUntil { flow.state is DecisionPageState.Open }
        flow.select("q1", "a")
        flow.send(DecisionAction.SEND)
        awaitDecisionUntil { flow.unreachable }

        val open = assertIs<DecisionPageState.Open>(flow.state)
        assertNull(open.sending)
        assertNull(open.error)
        assertEquals(mapOf("q1" to "a"), open.selected)
        assertTrue(flow.loaded)
    }

    @Test
    fun httpSendFailureShowsTheErrorAndClearsSending() = runBlocking {
        val flow = DecisionPageFlow(
            client = DecisionFlowFakeClient(
                decisionResult = { _, _, _ ->
                    throw BridgeResponseException(502, "model unavailable")
                },
            ),
            sessionId = "ses_x",
            scope = this,
        )

        flow.load()
        awaitDecisionUntil { flow.state is DecisionPageState.Open }
        flow.select("q1", "a")
        flow.send(DecisionAction.SEND)
        awaitDecisionUntil {
            flow.state is DecisionPageState.Open &&
                (flow.state as DecisionPageState.Open).error != null
        }

        val open = assertIs<DecisionPageState.Open>(flow.state)
        assertNull(open.sending)
        assertEquals("Could not send the decision", open.error)
        assertEquals(mapOf("q1" to "a"), open.selected)
        assertFalse(flow.unreachable)
    }
}
