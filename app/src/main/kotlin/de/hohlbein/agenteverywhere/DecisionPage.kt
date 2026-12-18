package de.hohlbein.agenteverywhere

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DecisionAction
import de.hohlbein.agenteverywhere.shared.DecisionOption
import de.hohlbein.agenteverywhere.shared.DecisionPageState
import de.hohlbein.agenteverywhere.shared.DecisionQuestion
import de.hohlbein.agenteverywhere.shared.send
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DecisionPage(
    sessionId: String?,
    client: BridgeClient,
) {
    var state by remember { mutableStateOf<DecisionPageState>(DecisionPageState.Loading) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(sessionId) {
        state = if (sessionId == null) {
            DecisionPageState.Failed("No session")
        } else {
            withContext(Dispatchers.IO) {
                runCatching { DecisionPageState.loaded(client.card(sessionId)) }
                    .getOrElse { DecisionPageState.Failed("Could not load the card") }
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        when (val current = state) {
            DecisionPageState.Loading -> CenteredMessage { CircularProgressIndicator() }
            is DecisionPageState.Closed -> CenteredMessage { Text(current.message) }
            is DecisionPageState.Failed -> CenteredMessage { Text(current.message) }
            is DecisionPageState.Open -> DecisionForm(
                state = current,
                onSelect = { questionId, optionId ->
                    val open = state as? DecisionPageState.Open
                    if (open != null) state = open.select(questionId, optionId)
                },
                onSend = { action ->
                    val open = state as? DecisionPageState.Open
                    val id = sessionId
                    if (
                        open != null &&
                        open.sending == null &&
                        open.answers.isNotEmpty() &&
                        id != null
                    ) {
                        val started = open.startSending(action)
                        state = started
                        scope.launch {
                            val next = withContext(Dispatchers.IO) {
                                runCatching {
                                    started.send(id, action) { session, questionId, optionId, end ->
                                        client.decision(session, questionId, optionId, end)
                                    }
                                }
                            }
                            state = next.getOrElse { started.failed() }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun CenteredMessage(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun DecisionForm(
    state: DecisionPageState.Open,
    onSelect: (String, String) -> Unit,
    onSend: (DecisionAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(state.card.title, style = MaterialTheme.typography.headlineSmall)
            if (state.card.subtitle.isNotBlank()) {
                Text(
                    state.card.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        state.card.questions.forEach { question ->
            QuestionSection(
                question = question,
                selected = state.selected[question.id],
                enabled = state.sending == null,
                onSelect = { optionId -> onSelect(question.id, optionId) },
            )
        }
        state.error?.let { error ->
            Text(
                error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = { onSend(DecisionAction.SEND) },
                enabled = state.sending == null && state.answers.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                ButtonContent(label = "Send", busy = state.sending == DecisionAction.SEND)
            }
            OutlinedButton(
                onClick = { onSend(DecisionAction.SEND_AND_END) },
                enabled = state.sending == null && state.answers.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                ButtonContent(
                    label = "Send and end",
                    busy = state.sending == DecisionAction.SEND_AND_END,
                )
            }
        }
    }
}

@Composable
private fun ButtonContent(label: String, busy: Boolean) {
    if (busy) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = LocalContentColor.current,
            strokeWidth = 2.dp,
        )
    } else {
        Text(label)
    }
}

@Composable
private fun QuestionSection(
    question: DecisionQuestion,
    selected: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(question.label, style = MaterialTheme.typography.titleMedium)
        question.options.forEach { option ->
            OptionRow(
                option = option,
                selected = option.id == selected,
                recommended = option.id == question.recommended,
                enabled = enabled,
                onClick = { onSelect(option.id) },
            )
        }
    }
}

@Composable
private fun OptionRow(
    option: DecisionOption,
    selected: Boolean,
    recommended: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(option.label, style = MaterialTheme.typography.bodyLarge)
                option.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (recommended) {
                    Text(
                        "Recommended",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
