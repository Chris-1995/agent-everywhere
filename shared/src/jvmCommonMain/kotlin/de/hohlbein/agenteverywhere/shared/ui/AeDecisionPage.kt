package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DecisionAction
import de.hohlbein.agenteverywhere.shared.DecisionOption
import de.hohlbein.agenteverywhere.shared.DecisionPageFlow
import de.hohlbein.agenteverywhere.shared.DecisionPageState
import de.hohlbein.agenteverywhere.shared.DecisionQuestion
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.bridgeStatus

@Composable
fun AeDecisionPage(
    sessionId: String?,
    client: BridgeClient,
    onBack: (() -> Unit)? = null,
    sessionTitle: String? = null,
    vpnConnected: Boolean = true,
    contentPadding: Dp = DesignTokens.Spacing.Space4.dp,
) {
    var revision by remember(sessionId) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val flow = remember(client, sessionId) {
        DecisionPageFlow(client, sessionId, scope) { revision++ }
    }

    LaunchedEffect(flow) {
        flow.load()
    }

    rememberReconnect(
        key = sessionId,
        vpnConnected = vpnConnected,
        loaded = flow.loaded,
        unreachable = flow.unreachable,
    ) { flow.load() }

    val snapshot = remember(flow, revision) {
        Triple(flow.state, flow.loading, flow.unreachable)
    }
    val state = snapshot.first
    val loading = snapshot.second
    val unreachable = snapshot.third
    val status = ConnectionStatus.of(
        bridgeStatus(checking = loading, unreachable = unreachable),
        vpnConnected,
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 960.dp)
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    if (onBack != null) {
                        TextButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("decision_back"),
                        ) {
                            Text("Back", style = AeTheme.type.label)
                        }
                    }
                    if (sessionTitle != null) {
                        Text(
                            sessionTitle.ifBlank { "Decision" },
                            modifier = Modifier.weight(1f),
                            style = AeTheme.type.headline,
                            color = AeTheme.colors.ink,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    AeStatusIndicators(status)
                }
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    when (val current = state) {
                        DecisionPageState.Loading -> AeCenteredMessage {
                            CircularProgressIndicator()
                        }
                        is DecisionPageState.Closed -> AeCenteredMessage {
                            Text(current.message, style = AeTheme.type.body)
                        }
                        is DecisionPageState.Failed -> AeCenteredMessage {
                            if (!unreachable) {
                                Text(
                                    current.message,
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                            }
                        }
                        is DecisionPageState.Open -> AeDecisionForm(
                            state = current,
                            onSelect = { questionId, optionId ->
                                flow.select(questionId, optionId)
                            },
                            onSend = { action -> flow.send(action) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AeDecisionForm(
    state: DecisionPageState.Open,
    onSelect: (String, String) -> Unit,
    onSend: (DecisionAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space6.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp)) {
            Text(state.card.title, style = AeTheme.type.headline, color = AeTheme.colors.ink)
            if (state.card.subtitle.isNotBlank()) {
                Text(
                    state.card.subtitle,
                    style = AeTheme.type.body,
                    color = AeTheme.colors.inkMuted,
                )
            }
        }
        state.card.questions.forEach { question ->
            AeQuestionSection(
                question = question,
                selected = state.selected[question.id],
                enabled = state.sending == null,
                onSelect = { optionId -> onSelect(question.id, optionId) },
            )
        }
        state.error?.let { error ->
            Text(error, style = AeTheme.type.body, color = AeTheme.colors.danger)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            Button(
                onClick = { onSend(DecisionAction.SEND) },
                enabled = state.sending == null && state.answers.isNotEmpty(),
                modifier = Modifier.weight(1f).testTag("decision_send"),
                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AeTheme.colors.primary,
                    contentColor = AeTheme.colors.onPrimary,
                    disabledContainerColor = AeTheme.colors.line,
                    disabledContentColor = AeTheme.colors.inkMuted,
                ),
            ) {
                AeDecisionButtonContent(
                    label = "Send",
                    busy = state.sending == DecisionAction.SEND,
                )
            }
            OutlinedButton(
                onClick = { onSend(DecisionAction.SEND_AND_END) },
                enabled = state.sending == null && state.answers.isNotEmpty(),
                modifier = Modifier.weight(1f).testTag("decision_send_end"),
                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = AeTheme.colors.primary,
                    disabledContentColor = AeTheme.colors.inkMuted,
                ),
            ) {
                AeDecisionButtonContent(
                    label = "Send and end",
                    busy = state.sending == DecisionAction.SEND_AND_END,
                )
            }
        }
    }
}

@Composable
private fun AeDecisionButtonContent(label: String, busy: Boolean) {
    if (busy) {
        CircularProgressIndicator(
            modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
            color = LocalContentColor.current,
            strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
        )
    } else {
        Text(label, style = AeTheme.type.label)
    }
}

@Composable
private fun AeQuestionSection(
    question: DecisionQuestion,
    selected: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp)) {
        Text(question.label, style = AeTheme.type.label, color = AeTheme.colors.ink)
        question.options.forEach { option ->
            AeOptionRow(
                option = option,
                selected = option.id == selected,
                recommended = option.id == question.recommended,
                enabled = enabled,
                testTag = "decision_option_${question.id}_${option.id}",
                onClick = { onSelect(option.id) },
            )
        }
    }
}

@Composable
private fun AeOptionRow(
    option: DecisionOption,
    selected: Boolean,
    recommended: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = if (selected) AeTheme.colors.primarySoft else AeTheme.colors.surfaceRaised,
        contentColor = AeTheme.colors.ink,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space3.dp,
                vertical = DesignTokens.Spacing.Space2.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
                colors = RadioButtonDefaults.colors(
                    selectedColor = AeTheme.colors.primary,
                    unselectedColor = AeTheme.colors.lineStrong,
                    disabledSelectedColor = AeTheme.colors.inkMuted,
                    disabledUnselectedColor = AeTheme.colors.line,
                ),
            )
            Spacer(Modifier.width(DesignTokens.Spacing.Space2.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(option.label, style = AeTheme.type.body, color = AeTheme.colors.ink)
                option.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                    Text(
                        hint,
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                    )
                }
                if (recommended) {
                    Text(
                        "Recommended",
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.primary,
                    )
                }
            }
        }
    }
}
