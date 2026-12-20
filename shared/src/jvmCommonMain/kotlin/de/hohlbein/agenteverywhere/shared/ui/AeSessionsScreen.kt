package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.latestMessagePreview

@Composable
fun AeSessionsScreen(
    state: PhoneSessionsState,
    vpnConnected: Boolean,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
    onRequestDelete: (Session) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    contentPadding: Dp = DesignTokens.Spacing.Space4.dp,
    headerActions: @Composable RowScope.() -> Unit = {},
) {
    val pendingDelete = state.find(state.pendingDeleteId)
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = onCancelDelete,
            modifier = Modifier
                .padding(horizontal = DesignTokens.Spacing.Space4.dp)
                .widthIn(max = 480.dp)
                .testTag("delete_dialog"),
            shape = RoundedCornerShape(DesignTokens.Radius.Large.dp),
            containerColor = AeTheme.colors.surfaceRaised,
            titleContentColor = AeTheme.colors.ink,
            textContentColor = AeTheme.colors.inkMuted,
            tonalElevation = 0.dp,
            title = {
                Text(
                    "Delete session?",
                    style = AeTheme.type.title,
                    color = AeTheme.colors.ink,
                )
            },
            text = {
                Text(
                    if (pendingDelete.title.isBlank()) {
                        "This session and its history will be deleted."
                    } else {
                        "\"${pendingDelete.title}\" and its history will be deleted."
                    },
                    style = AeTheme.type.body,
                    color = AeTheme.colors.inkMuted,
                )
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                ) {
                    OutlinedButton(
                        onClick = onCancelDelete,
                        modifier = Modifier.weight(1f).testTag("delete_cancel"),
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = AeTheme.colors.ink,
                        ),
                    ) {
                        Text("Cancel", style = AeTheme.type.label)
                    }
                    Button(
                        onClick = onConfirmDelete,
                        modifier = Modifier.weight(1f).testTag("delete_confirm"),
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AeTheme.colors.dangerSoft,
                            contentColor = AeTheme.colors.danger,
                        ),
                    ) {
                        Text("Delete", style = AeTheme.type.label)
                    }
                }
            },
        )
    }
    val status = ConnectionStatus.of(
        bridgeStatus(checking = state.loading, unreachable = state.unreachable),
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
                    Text(
                        "Sessions",
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                    AeStatusIndicators(status)
                    headerActions()
                }
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    val sessions = state.sessions
                    val loadError = state.loadError
                    val createError = state.createError?.takeIf { !state.unreachable }
                    if (sessions == null) {
                        if (loadError != null) {
                            AeCenteredMessage {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                                ) {
                                    Text(
                                        loadError,
                                        style = AeTheme.type.body,
                                        color = AeTheme.colors.danger,
                                    )
                                    AePrimaryButton(label = "Retry", onClick = onRetryLoad)
                                }
                            }
                        } else if (state.unreachable) {
                            AeCenteredMessage {
                                AePrimaryButton(label = "Retry", onClick = onRetryLoad)
                            }
                        } else {
                            AeCenteredMessage { CircularProgressIndicator() }
                        }
                    } else if (state.creating) {
                        AeCreatingMessage()
                    } else if (sessions.isEmpty()) {
                        if (loadError != null) {
                            AeCenteredMessage {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                                ) {
                                    Text(
                                        loadError,
                                        style = AeTheme.type.body,
                                        color = AeTheme.colors.danger,
                                    )
                                    AePrimaryButton(label = "Retry", onClick = onRetryLoad)
                                }
                            }
                        } else if (createError != null || state.unreachable) {
                            AeCenteredMessage {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                                ) {
                                    createError?.let { error ->
                                        Text(
                                            error,
                                            style = AeTheme.type.body,
                                            color = AeTheme.colors.danger,
                                        )
                                    }
                                    AePrimaryButton(label = "Retry", onClick = onCreate)
                                }
                            }
                        } else if (state.createDirectly) {
                            AeCreatingMessage()
                        } else {
                            AeCenteredMessage { CircularProgressIndicator() }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                        ) {
                            loadError?.let { error ->
                                AeErrorRow(message = error, onAction = onRetryLoad)
                            }
                            createError?.let { error ->
                                AeErrorRow(message = error, onAction = onCreate)
                            }
                            state.deleteError?.let { error ->
                                Text(
                                    error,
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                            }
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                            ) {
                                item {
                                    AeNewSessionRow(onClick = onCreate)
                                }
                                items(sessions, key = { it.id }) { session ->
                                    AeSessionRow(
                                        session = session,
                                        deleting = state.deletingSessionId != null,
                                        onClick = { onOpen(session) },
                                        onDelete = { onRequestDelete(session) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AeCreatingMessage() {
    AeCenteredMessage {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            CircularProgressIndicator()
            Text(
                "Creating session",
                style = AeTheme.type.body,
                color = AeTheme.colors.inkMuted,
            )
        }
    }
}

@Composable
private fun AeNewSessionRow(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("new_session")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.primarySoft,
        contentColor = AeTheme.colors.primary,
    ) {
        Text(
            "+ New Session",
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            style = AeTheme.type.label,
        )
    }
}

@Composable
private fun AeSessionRow(
    session: Session,
    deleting: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("session_row_${session.id}")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.surfaceRaised,
        contentColor = AeTheme.colors.ink,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            Icon(
                imageVector = AeIcons.session(session.kind),
                contentDescription = session.kind.wire,
                modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                tint = AeTheme.colors.inkMuted,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
            ) {
                if (session.title.isNotBlank()) {
                    Text(
                        session.title,
                        style = AeTheme.type.label,
                        color = AeTheme.colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    latestMessagePreview(session.messages) ?: NO_MESSAGES_PREVIEW,
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("session_menu_${session.id}"),
                    enabled = !deleting,
                ) {
                    Icon(
                        imageVector = AeIcons.Overflow,
                        contentDescription = "More actions",
                        modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                        tint = AeTheme.colors.inkMuted,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                "Delete",
                                style = AeTheme.type.label,
                                color = AeTheme.colors.danger,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("session_delete_${session.id}"),
                    )
                }
            }
        }
    }
}
