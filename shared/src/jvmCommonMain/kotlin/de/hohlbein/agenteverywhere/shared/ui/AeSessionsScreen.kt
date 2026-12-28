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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.AppVersionInfo
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.ServerSessionsApi
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.hasLavishPage
import de.hohlbein.agenteverywhere.shared.latestMessagePreviewInlines
import kotlinx.coroutines.launch

@Composable
fun AeSessionsScreen(
    state: PhoneSessionsState,
    client: ServerSessionsApi,
    versionInfo: AppVersionInfo,
    vpnConnected: Boolean,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
    onAddExisting: (Session) -> Unit,
    onRequestDelete: (Session) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    contentPadding: Dp = DesignTokens.Spacing.Space4.dp,
    headerActions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
) {
    var addExistingOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    val pendingDelete = state.find(state.pendingDeleteId)
    if (pendingDelete != null) {
        AeDeleteSessionDialog(
            sessionTitle = pendingDelete.title,
            onCancel = onCancelDelete,
            onConfirm = onConfirmDelete,
        )
    }
    if (aboutOpen) {
        AeAboutDialog(
            versionInfo = versionInfo,
            onDismiss = { aboutOpen = false },
        )
    }
    if (addExistingOpen) {
        AeAddExistingDialog(
            client = client,
            onDismiss = { addExistingOpen = false },
            onSelect = { session ->
                addExistingOpen = false
                onAddExisting(session)
            },
        )
    }
    val status = ConnectionStatus.of(
        bridgeStatus(checking = state.loading, unreachable = state.unreachable),
        vpnConnected,
    )
    val actionsEnabled = !status.offline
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
                banner()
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
                            if (state.unreachable && loadError == null) {
                                AeRetryActionRow(
                                    onClick = if (state.createError != null) onCreate else onRetryLoad,
                                )
                            }
                            createError?.let { error ->
                                AeErrorRow(message = error, onAction = onCreate)
                            }
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("sessions_list"),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                            ) {
                                item(key = "actions") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(
                                            DesignTokens.Spacing.Space2.dp,
                                        ),
                                    ) {
                                        AeSessionActionButton(
                                            label = "+ New Session",
                                            tag = "new_session",
                                            container = AeTheme.colors.primarySoft,
                                            content = AeTheme.colors.primary,
                                            enabled = actionsEnabled,
                                            modifier = Modifier.weight(1f),
                                            onClick = onCreate,
                                        )
                                        AeSessionActionButton(
                                            label = "Add Existing",
                                            tag = "add_existing",
                                            container = AeTheme.colors.secondarySoft,
                                            content = AeTheme.colors.secondary,
                                            enabled = actionsEnabled,
                                            modifier = Modifier.weight(1f),
                                            onClick = { addExistingOpen = true },
                                        )
                                    }
                                }
                                items(sessions, key = { it.id }) { session ->
                                    AeSessionRow(
                                        session = session,
                                        onClick = { onOpen(session) },
                                        onDelete = { onRequestDelete(session) },
                                    )
                                }
                                item(key = "about") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("sessions_about_row"),
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        TextButton(
                                            onClick = { aboutOpen = true },
                                            modifier = Modifier.testTag("sessions_about"),
                                        ) {
                                            Text(
                                                "About",
                                                style = AeTheme.type.label,
                                                color = AeTheme.colors.inkMuted,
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
    }
}

@Composable
private fun AeRetryActionRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = onClick) {
            Text("Retry", style = AeTheme.type.label)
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
private fun AeSessionActionButton(
    label: String,
    tag: String,
    container: Color,
    content: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = if (enabled) container else AeTheme.colors.surfaceSunken,
        contentColor = if (enabled) content else AeTheme.colors.inkMuted,
    ) {
        Text(
            label,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            style = AeTheme.type.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AeSessionRow(
    session: Session,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value -> value != SwipeToDismissBoxValue.StartToEnd },
    )
    val scope = rememberCoroutineScope()
    val deleteRevealed = dismissState.currentValue == SwipeToDismissBoxValue.EndToStart
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (deleteRevealed) {
                            Modifier
                                .testTag("session_swipe_delete_${session.id}")
                                .clickable(role = Role.Button) {
                                    scope.launch { dismissState.reset() }
                                    onDelete()
                                }
                        } else {
                            Modifier.clearAndSetSemantics {}
                        },
                    ),
                shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
                color = AeTheme.colors.danger,
                contentColor = AeTheme.colors.surface,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = DesignTokens.Spacing.Space4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text("Delete", style = AeTheme.type.label)
                }
            }
        },
    ) {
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
            ) {
                Icon(
                    imageVector = AeIcons.session(session.kind),
                    contentDescription = session.kind.wire,
                    modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                    tint = AeTheme.colors.inkMuted,
                )
                if (session.childrenRunning > 0) {
                    Text(
                        session.childrenRunning.toString(),
                        modifier = Modifier
                            .testTag("session_children_running_${session.id}")
                            // Own semantics node: the row's clickable surface merges its
                            // descendants, which would hide this count from the merged tree.
                            .semantics(mergeDescendants = true) {},
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.primary,
                        maxLines = 1,
                    )
                }
            }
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
            if (session.hasLavishPage) {
                Icon(
                    imageVector = AeIcons.Page,
                    contentDescription = "Lavish page",
                    modifier = Modifier
                        .size(DesignTokens.Spacing.Space4.dp)
                        .testTag("session_page_${session.id}")
                        // Own semantics node: the row's clickable surface merges its
                        // descendants, which would hide this indicator from the merged tree.
                        .semantics(mergeDescendants = true) {},
                    tint = AeTheme.colors.primary,
                )
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("session_menu_${session.id}"),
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
                                "Remove from list",
                                style = AeTheme.type.label,
                                color = AeTheme.colors.danger,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("session_remove_${session.id}"),
                    )
                }
            }
        }
        }
    }
}
