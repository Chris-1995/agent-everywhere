package de.hohlbein.agenteverywhere.shared

data class DecisionCard(
    val title: String = "",
    val subtitle: String = "",
    val questions: List<DecisionQuestion> = emptyList(),
    val answers: Map<String, String> = emptyMap(),
    val closed: Boolean = false,
)

data class DecisionQuestion(
    val id: String,
    val label: String,
    val options: List<DecisionOption> = emptyList(),
    val recommended: String? = null,
)

data class DecisionOption(
    val id: String,
    val label: String,
    val hint: String? = null,
)
