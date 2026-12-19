package de.hohlbein.agenteverywhere.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.phoneChatUi
import de.hohlbein.agenteverywhere.shared.restoreFailedSend
import kotlinx.coroutines.launch

@Composable
fun DesktopChatScreen(
    session: Session,
    client: BridgeClient,
    onBack: () -> Unit,
) {
    val state = remember(session.id) { ChatState(client, session.id) }
    var revision by remember(session.id) { mutableStateOf(0) }
    var input by remember(session.id) { mutableStateOf("") }
    var loadInFlight by remember(session.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val load: () -> Unit = {
        if (!loadInFlight) {
            loadInFlight = true
            state.beginLoad()
            scope.launch {
                state.load()
                loadInFlight = false
                revision++
            }
        }
    }

    LaunchedEffect(session.id) {
        load()
    }

    val ui = remember(revision, loadInFlight, input, session.page) {
        phoneChatUi(state, input, session.page)
    }
    val status = ConnectionStatus.of(
        bridgeStatus(
            checking = state.messages == null || state.reloading,
            unreachable = state.unreachable,
        ),
        vpnConnected = true,
    )

    val send: () -> Unit = {
        if (ui.canSend) {
            val text = input
            input = ""
            scope.launch {
                val handled = state.send(text) { revision++ }
                if (handled && state.error != null) {
                    input = restoreFailedSend(text, input)
                }
            }
        }
    }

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
                    .padding(DesignTokens.Spacing.Space6.dp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    TextButton(onClick = onBack) {
                        Text("Back", style = AeTheme.type.label)
                    }
                    Text(
                        session.title.ifBlank { "(untitled)" },
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.headline,
                        color = AeTheme.colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    DesktopStatusIndicators(status)
                }

                if (ui.loading) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                    ) {
                        if (ui.messages.isEmpty() && !ui.waiting && !ui.bridgeOffline) {
                            item {
                                Text(
                                    "No messages yet",
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.inkMuted,
                                )
                            }
                        }
                        items(ui.messages) { message -> DesktopMessageRow(message) }
                        if (ui.waiting) {
                            item { DesktopWaitingRow() }
                        }
                    }
                }

                ui.error?.let { message ->
                    Text(message, style = AeTheme.type.body, color = AeTheme.colors.danger)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Message", style = AeTheme.type.body) },
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = AeTheme.colors.ink,
                            unfocusedTextColor = AeTheme.colors.ink,
                            focusedBorderColor = AeTheme.colors.primary,
                            unfocusedBorderColor = AeTheme.colors.lineStrong,
                            focusedContainerColor = AeTheme.colors.surfaceSunken,
                            unfocusedContainerColor = AeTheme.colors.surfaceSunken,
                            cursorColor = AeTheme.colors.primary,
                            focusedPlaceholderColor = AeTheme.colors.inkMuted,
                            unfocusedPlaceholderColor = AeTheme.colors.inkMuted,
                        ),
                    )
                    Button(
                        onClick = send,
                        enabled = ui.canSend,
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AeTheme.colors.primary,
                            contentColor = AeTheme.colors.onPrimary,
                            disabledContainerColor = AeTheme.colors.line,
                            disabledContentColor = AeTheme.colors.inkMuted,
                        ),
                    ) {
                        if (ui.waiting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
                                color = LocalContentColor.current,
                                strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                            )
                        } else {
                            Text("Send", style = AeTheme.type.label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopWaitingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
            color = AeTheme.colors.primary,
            strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
        )
        Text(
            "Waiting for the answer",
            style = AeTheme.type.body,
            color = AeTheme.colors.inkMuted,
        )
    }
}

@Composable
private fun DesktopMessageRow(message: Message) {
    val fromUser = message.role == "user"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = if (fromUser) AeTheme.colors.primarySoft else AeTheme.colors.surfaceRaised,
        contentColor = AeTheme.colors.ink,
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space3.dp,
                vertical = DesignTokens.Spacing.Space2.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (fromUser) "Me" else "Agent",
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                )
                if (message.time > 0) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatTime(message.time),
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                    )
                }
            }
            Text(message.text, style = AeTheme.type.body, color = AeTheme.colors.ink)
        }
    }
}
