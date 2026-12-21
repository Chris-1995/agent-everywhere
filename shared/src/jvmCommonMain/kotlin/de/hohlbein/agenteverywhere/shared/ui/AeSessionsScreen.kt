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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import de.hohlbein.agenteverywhere.shared.latestMessagePreviewInlines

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
        AeDeleteSessionDialog(
            sessionTitle = pendingDelete.title,
            onCancel = onCancelDelete,
            onConfirm = onConfirmDelete,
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
                        modifier = Modifier.weight(1f).testTag("sessions_header"),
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
                            AeCenteredMessage {
                                CircularProgressIndicator(modifier = Modifier.testTag("sessions_loading"))
                            }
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
                            AeCenteredMessage {
                                CircularProgressIndicator(modifier = Modifier.testTag("sessions_loading"))
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                        ) {
                            if (state.loading) {
                                AeReloadRow()
                            }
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("sessions_list"),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                            ) {
                                item {
                                    AeNewSessionRow(onClick = onCreate)
                                }
                                items(sessions, key = { it.id }) { session ->
                                    AeSessionRow(
                                        session = session,
                                        deleting = state.deletingSessionId == session.id,
                                        deleteEnabled = state.deletingSessionId == null,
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
private fun AeReloadRow() {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("sessions_reloading"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
            color = AeTheme.colors.primary,
            strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
        )
        Text(
            "Reloading sessions",
            style = AeTheme.type.caption,
            color = AeTheme.colors.inkMuted,
        )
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
    deleteEnabled: Boolean,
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
                val preview = remember(session.messages) {
                    latestMessagePreviewInlines(session.messages)
                }
                if (preview == null) {
                    Text(
                        NO_MESSAGES_PREVIEW,
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    AeMarkdownInlineText(
                        inlines = preview,
                        modifier = Modifier.fillMaxWidth(),
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (deleting) {
                Text(
                    "Deleting…",
                    modifier = Modifier.testTag("session_deleting_${session.id}"),
                    style = AeTheme.type.label,
                    color = AeTheme.colors.inkMuted,
                )
            } else {
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.testTag("session_menu_${session.id}"),
                        enabled = deleteEnabled && !deleting,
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
}
