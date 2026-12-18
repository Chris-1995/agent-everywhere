package de.hohlbein.agenteverywhere.car

import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.DecisionCard

fun buildDecisionTemplate(
    title: String,
    card: DecisionCard? = null,
    loading: Boolean = false,
    sending: Boolean = false,
    error: String? = null,
    canEnd: Boolean = false,
    onSelect: (questionId: String, optionId: String) -> Unit = { _, _ -> },
    onSendAndEnd: () -> Unit = {},
): ListTemplate {
    val headerTitle = card?.title?.takeIf { it.isNotBlank() } ?: title
    if (loading) return loadingTemplate(headerTitle)

    val rows = mutableListOf<Row>()
    if (card == null) {
        rows += Row.Builder().setTitle(error ?: "No decision").build()
    } else {
        if (card.subtitle.isNotBlank()) {
            rows += Row.Builder().setTitle(card.subtitle).build()
        }
        val openQuestions = card.questions.filter { it.id !in card.answers }
        openQuestions.forEach { question ->
            rows += Row.Builder().setTitle(question.label).build()
            question.options.forEach { option ->
                val detail = listOfNotNull(
                    option.hint?.takeIf { it.isNotBlank() },
                    "Recommended".takeIf { option.id == question.recommended },
                ).joinToString(" · ")
                val row = Row.Builder()
                    .setTitle(option.label)
                    .setOnClickListener { onSelect(question.id, option.id) }
                if (detail.isNotEmpty()) row.addText(detail)
                rows += row.build()
            }
        }
        if (openQuestions.isEmpty()) {
            rows += Row.Builder().setTitle("All questions answered").build()
        }
        if (canEnd && !sending) {
            rows += Row.Builder()
                .setTitle("Send and end")
                .setOnClickListener { onSendAndEnd() }
                .build()
        }
        if (error != null) {
            rows += Row.Builder().setTitle(error).build()
        }
    }

    val list = ItemList.Builder()
    rows.forEach { list.addItem(it) }
    return ListTemplate.Builder()
        .setHeader(Header.Builder().setTitle(headerTitle).build())
        .setSingleList(list.build())
        .build()
}
