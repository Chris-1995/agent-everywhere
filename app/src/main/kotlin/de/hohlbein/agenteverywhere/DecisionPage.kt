package de.hohlbein.agenteverywhere

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DecisionAction
import de.hohlbein.agenteverywhere.shared.DecisionOption
import de.hohlbein.agenteverywhere.shared.DecisionPageState
import de.hohlbein.agenteverywhere.shared.DecisionQuestion
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import de.hohlbein.agenteverywhere.shared.send
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DecisionPage(
    sessionId: String?,
    client: BridgeClient,
    onBack: (() -> Unit)? = null,
) {
    var state by remember { mutableStateOf<DecisionPageState>(DecisionPageState.Loading) }
    var loaded by remember { mutableStateOf(false) }
    var unreachable by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadInFlight by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val vpnConnected = rememberVpnConnection()

    val load: () -> Unit = {
        val id = sessionId
        if (!loadInFlight) {
            loadInFlight = true
            if (id == null) {
                state = DecisionPageState.Failed("No session")
                loading = false
                loaded = false
                unreachable = false
                loadInFlight = false
            } else {
                val keepSelected = (state as? DecisionPageState.Open)?.selected.orEmpty()
                loading = true
                unreachable = false
                state = DecisionPageState.Loading
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { client.card(id) }
                    }
                    result.fold(
                        onSuccess = { card ->
                            state = DecisionPageState.loaded(card, keepSelected)
                            loaded = true
                            unreachable = false
                        },
                        onFailure = { error ->
                            val down = error.isBridgeUnreachable()
                            unreachable = down
                            loaded = false
                            state = DecisionPageState.Failed(
                                if (down) "" else "Could not load the card",
                            )
                        },
                    )
                    loading = false
                    loadInFlight = false
                }
            }
        }
    }

    LaunchedEffect(sessionId) {
        load()
    }

    BackHandler(enabled = onBack != null) { onBack?.invoke() }

    rememberVpnReconnect(
        key = sessionId,
        vpnConnected = vpnConnected,
        loaded = loaded,
        unreachable = unreachable,
    ) { load() }

    val status = ConnectionStatus.of(
        bridgeStatus(checking = loading, unreachable = unreachable),
        vpnConnected,
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            if (onBack != null) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier
                        .padding(
                            start = DesignTokens.Spacing.Space2.dp,
                            top = DesignTokens.Spacing.Space2.dp,
                        )
                        .testTag("decision_back"),
                ) {
                    Text("Back", style = AeTheme.type.label)
                }
            }
            PhoneStatusIndicators(
                status = status,
                modifier = Modifier.padding(
                    start = DesignTokens.Spacing.Space4.dp,
                    end = DesignTokens.Spacing.Space4.dp,
                    top = DesignTokens.Spacing.Space4.dp,
                ),
            )
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when (val current = state) {
                    DecisionPageState.Loading -> CenteredMessage { CircularProgressIndicator() }
                    is DecisionPageState.Closed -> CenteredMessage {
                        Text(current.message, style = AeTheme.type.body)
                    }
                    is DecisionPageState.Failed -> CenteredMessage {
                        if (!unreachable) {
                            Text(
                                current.message,
                                style = AeTheme.type.body,
                                color = AeTheme.colors.danger,
                            )
                        }
                    }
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
                                    state = next.fold(
                                        onSuccess = {
                                            unreachable = false
                                            loaded = true
                                            it
                                        },
                                        onFailure = { error ->
                                            val down = error.isBridgeUnreachable()
                                            unreachable = down
                                            if (down) {
                                                started.copy(sending = null, error = null)
                                            } else {
                                                started.failed()
                                            }
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(DesignTokens.Spacing.Space6.dp),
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
            .padding(DesignTokens.Spacing.Space4.dp),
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
                style = AeTheme.type.body,
                color = AeTheme.colors.danger,
            )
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
                ButtonContent(label = "Send", busy = state.sending == DecisionAction.SEND)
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
            modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
            color = LocalContentColor.current,
            strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
        )
    } else {
        Text(label, style = AeTheme.type.label)
    }
}

@Composable
private fun QuestionSection(
    question: DecisionQuestion,
    selected: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp)) {
        Text(question.label, style = AeTheme.type.label, color = AeTheme.colors.ink)
        question.options.forEach { option ->
            OptionRow(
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
private fun OptionRow(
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
