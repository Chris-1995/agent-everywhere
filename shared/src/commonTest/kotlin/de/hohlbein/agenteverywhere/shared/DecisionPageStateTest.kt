package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DecisionPageStateTest {
    private val card = DecisionCard(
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

    @Test
    fun missingCardMapsToClosed() {
        assertEquals(DecisionPageState.Closed(), DecisionPageState.loaded(null))
    }

    @Test
    fun cardMapsToOpenWithExistingAnswersSelected() {
        val answered = card.copy(answers = mapOf("q1" to "a"))

        val state = DecisionPageState.loaded(answered)

        val open = assertIs<DecisionPageState.Open>(state)
        assertEquals(answered, open.card)
        assertEquals(mapOf("q1" to "a"), open.selected)
        assertEquals(listOf("q1" to "a"), open.answers)
    }

    @Test
    fun selectUpdatesSelectionAndAnswersInQuestionOrder() {
        var open = assertIs<DecisionPageState.Open>(DecisionPageState.loaded(card))

        open = open.select("q2", "keep")
        open = open.select("q1", "a")

        assertEquals(listOf("q1" to "a", "q2" to "keep"), open.answers)
    }

    @Test
    fun sendMapsSelectedAnswersToPostsWithoutEndFlag() {
        val state = assertIs<DecisionPageState.Open>(
            DecisionPageState.loaded(card).let {
                assertIs<DecisionPageState.Open>(it).select("q1", "a").select("q2", "keep")
            },
        )
        val started = state.startSending(DecisionAction.SEND)
        val calls = mutableListOf<List<Any>>()
        val answered = mutableMapOf<String, String>()

        val next = started.send("ses_x", DecisionAction.SEND) { id, questionId, optionId, end ->
            calls += listOf(id, questionId, optionId, end)
            answered[questionId] = optionId
            card.copy(answers = answered.toMap())
        }

        val expected: List<List<Any>> = listOf(
            listOf("ses_x", "q1", "a", false),
            listOf("ses_x", "q2", "keep", false),
        )
        assertEquals(expected, calls)
        val open = assertIs<DecisionPageState.Open>(next)
        assertNull(open.sending)
        assertEquals(mapOf("q1" to "a", "q2" to "keep"), open.selected)
    }

    @Test
    fun sendAndEndSetsEndFlagOnLastAnswerAndCloses() {
        val open = assertIs<DecisionPageState.Open>(DecisionPageState.loaded(card))
            .select("q1", "a")
            .select("q2", "drop")
        val started = open.startSending(DecisionAction.SEND_AND_END)
        val calls = mutableListOf<Pair<String, Boolean>>()

        val next = started.send("ses_x", DecisionAction.SEND_AND_END) { _, questionId, _, end ->
            calls += questionId to end
            card.copy(answers = card.answers + (questionId to "x"))
        }

        assertEquals(listOf("q1" to false, "q2" to true), calls)
        assertIs<DecisionPageState.Closed>(next)
    }

    @Test
    fun closedCardDuringSendMapsToClosed() {
        val started = assertIs<DecisionPageState.Open>(DecisionPageState.loaded(card))
            .select("q1", "a")
            .startSending(DecisionAction.SEND)

        val next = started.send("ses_x", DecisionAction.SEND) { _, _, _, _ -> null }

        assertIs<DecisionPageState.Closed>(next)
    }

    @Test
    fun failureClearsSendingAndKeepsSelection() {
        val started = assertIs<DecisionPageState.Open>(DecisionPageState.loaded(card))
            .select("q1", "a")
            .startSending(DecisionAction.SEND)

        assertEquals(DecisionAction.SEND, started.sending)
        val failed = started.failed()

        assertNull(failed.sending)
        assertEquals(mapOf("q1" to "a"), failed.selected)
        assertTrue(failed.error != null)
    }

    @Test
    fun reloadMergesPendingSelectionWithServerAnswers() {
        val answered = card.copy(answers = mapOf("q2" to "keep"))
        val pending = mapOf("q1" to "b", "gone" to "x", "q2" to "drop")

        val state = DecisionPageState.loaded(answered, pending)

        val open = assertIs<DecisionPageState.Open>(state)
        assertEquals(mapOf("q1" to "b", "q2" to "drop"), open.selected)
    }

    @Test
    fun reloadDropsPendingSelectionForInvalidOption() {
        val state = DecisionPageState.loaded(card, mapOf("q1" to "missing"))

        val open = assertIs<DecisionPageState.Open>(state)
        assertTrue(open.selected.isEmpty())
    }

    @Test
    fun selectionIsIgnoredWhileSending() {
        val started = assertIs<DecisionPageState.Open>(DecisionPageState.loaded(card))
            .select("q1", "a")
            .startSending(DecisionAction.SEND)

        val next = started.select("q1", "b")

        assertEquals(mapOf("q1" to "a"), next.selected)
    }
}
