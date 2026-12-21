package de.hohlbein.agenteverywhere.car

import androidx.car.app.model.Action
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.DecisionOption
import de.hohlbein.agenteverywhere.shared.DecisionQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionTemplateTest {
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
        ),
    )

    @Test
    fun rendersTitleSubtitleQuestionOptionsHintAndRecommended() {
        val template = buildDecisionTemplate("Session", card)

        assertFalse(template.isLoading)
        assertEquals("Nightly run", template.header!!.title.toString())
        val rows = template.singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }
        assertTrue(titles.contains("Yesterday"))
        assertTrue(titles.contains("Which run?"))
        assertTrue(titles.contains("Last night"))
        assertTrue(titles.contains("Previous"))
        val lastNight = rows.first { it.title.toString() == "Last night" }
        assertEquals("00:30 · Recommended", lastNight.texts.single().toString())
        val previous = rows.first { it.title.toString() == "Previous" }
        assertTrue(previous.texts.isEmpty())
    }

    @Test
    fun decisionHeaderShowsABackButton() {
        val template = buildDecisionTemplate("Session", card)
        assertEquals(Action.BACK, template.header!!.startHeaderAction)
    }

    @Test
    fun answeredQuestionIsNotOfferedAgain() {
        val answered = card.copy(answers = mapOf("q1" to "a"))

        val template = buildDecisionTemplate("Session", answered)
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertFalse(titles.contains("Which run?"))
        assertFalse(titles.contains("Last night"))
        assertTrue(titles.contains("All questions answered"))
    }

    @Test
    fun sendAndEndRowOnlyWhenAnAnswerCanBeSent() {
        val without = buildDecisionTemplate("Session", card)
        assertFalse(
            without.singleList!!.items.map { (it as Row).title.toString() }
                .contains("Send and end"),
        )

        val with = buildDecisionTemplate("Session", card, canEnd = true)
        assertTrue(
            with.singleList!!.items.map { (it as Row).title.toString() }
                .contains("Send and end"),
        )

        val sending = buildDecisionTemplate("Session", card, canEnd = true, sending = true)
        assertFalse(
            sending.singleList!!.items.map { (it as Row).title.toString() }
                .contains("Send and end"),
        )
    }

    @Test
    fun loadingAndErrorStatesStillBuild() {
        val loading = buildDecisionTemplate("Nightly run", loading = true)
        assertTrue(loading.isLoading)

        val missing = buildDecisionTemplate("Nightly run", error = "Bridge down")
        assertEquals(
            "Bridge down",
            (missing.singleList!!.items.single() as Row).title.toString(),
        )
    }
}
