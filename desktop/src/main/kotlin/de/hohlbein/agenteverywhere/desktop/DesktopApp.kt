package de.hohlbein.agenteverywhere.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import de.hohlbein.agenteverywhere.shared.latestMessagePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SESSION_LIMIT = 10
private const val HISTORY_LIMIT = 5
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"
private const val DELETE_ERROR = "Could not delete the session"

@Composable
fun DesktopApp() {
    val store = remember { DesktopSettingsStore() }
    var settings by remember(store) { mutableStateOf(store.load()) }
    var showSettings by remember { mutableStateOf(false) }

    if (showSettings) {
        DesktopSettingsScreen(
            settings = settings,
            onSave = { updated ->
                val normalized = updated.normalized()
                store.save(normalized)
                settings = normalized
                showSettings = false
            },
            onCancel = { showSettings = false },
        )
    } else {
        val client = remember(settings) { HttpBridgeClient(settings.bridgeUrl) }
        DesktopScreens(
            client = client,
            settings = settings,
            onOpenSettings = { showSettings = true },
        )
    }
}

@Composable
private fun DesktopScreens(
    client: BridgeClient,
    settings: DesktopSettings,
    onOpenSettings: () -> Unit,
) {
    var state by remember(client) { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember(client) { mutableStateOf<Session?>(null) }
    var loadInFlight by remember(client) { mutableStateOf(false) }
    var reloadPending by remember(client) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val loadSessions: () -> Unit = {
        if (loadInFlight) {
            reloadPending = true
        } else {
            loadInFlight = true
            state = state.startLoad()
            scope.launch {
                while (true) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            client.sessionsWithMessages(
                                limit = SESSION_LIMIT,
                                historyLimit = HISTORY_LIMIT,
                            )
                        }
                    }
                    // A reload requested during this fetch makes its response stale.
                    if (reloadPending) {
                        reloadPending = false
                        state = state.startLoad()
                        continue
                    }
                    state = result.fold(
                        onSuccess = { state.loaded(it) },
                        onFailure = {
                            state.loadFailed(
                                message = it.message ?: LOAD_ERROR,
                                unreachable = it.isBridgeUnreachable(),
                            )
                        },
                    )
                    loadInFlight = false
                    break
                }
            }
        }
    }

    val createSession: () -> Unit = {
        if (!state.creating) {
            state = state.startCreate()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        client.createSession(
                            title = "",
                            channel = settings.channel,
                            device = "desktop",
                        )
                    }
                }
                result.onSuccess { id ->
                    val session = Session(id = id, title = "")
                    state = state.created(session).openedSessionHandled()
                    openSession = session
                }.onFailure {
                    state = state.createFailed(
                        message = it.message ?: CREATE_ERROR,
                        unreachable = it.isBridgeUnreachable(),
                    )
                }
            }
        }
    }

    val requestDelete: (Session) -> Unit = { session ->
        if (state.deletingSessionId == null) {
            state = state.requestDelete(session.id)
        }
    }

    val cancelDelete: () -> Unit = {
        if (state.deletingSessionId == null) {
            state = state.cancelDelete()
        }
    }

    val confirmDelete: () -> Unit = {
        val sessionId = state.pendingDeleteId
        if (sessionId != null && state.deletingSessionId == null) {
            state = state.startDelete(sessionId)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { client.deleteSession(sessionId) }
                }
                result.onSuccess {
                    state = state.deleted(sessionId)
                    loadSessions()
                }.onFailure {
                    state = state.deleteFailed(
                        message = it.message ?: DELETE_ERROR,
                        unreachable = it.isBridgeUnreachable(),
                    )
                }
            }
        }
    }

    LaunchedEffect(client) {
        loadSessions()
    }

    LaunchedEffect(state.createDirectly, openSession == null) {
        if (state.createDirectly && openSession == null) createSession()
    }

    val session = openSession
    if (session != null) {
        LaunchedEffect(session.id, settings.channel) {
            withContext(Dispatchers.IO) {
                runCatching { client.setChannel(session.id, settings.channel) }
            }
        }
        val backToList = {
            openSession = null
            loadSessions()
        }
        if (session.kind == SessionKind.DECISION) {
            DesktopDecisionPage(
                sessionId = session.id,
                sessionTitle = session.title,
                client = client,
                onBack = backToList,
            )
        } else {
            DesktopChatScreen(
                session = session,
                client = client,
                onBack = backToList,
            )
        }
    } else {
        DesktopSessionsScreen(
            state = state,
            onRetryLoad = loadSessions,
            onCreate = createSession,
            onOpen = { openSession = it },
            onRequestDelete = requestDelete,
            onConfirmDelete = confirmDelete,
            onCancelDelete = cancelDelete,
            onOpenSettings = onOpenSettings,
        )
    }
}

@Composable
private fun DesktopSessionsScreen(
    state: PhoneSessionsState,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
    onRequestDelete: (Session) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pendingDelete = state.find(state.pendingDeleteId)
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = onCancelDelete,
            title = {
                Text(
                    "Delete session?",
                    style = AeTheme.type.title,
                    color = AeTheme.colors.ink,
                )
            },
            text = {
                Text(
                    "\"${pendingDelete.title.ifBlank { "(untitled)" }}\" and its history will be deleted.",
                    style = AeTheme.type.body,
                    color = AeTheme.colors.inkMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmDelete) {
                    Text("Delete", style = AeTheme.type.label, color = AeTheme.colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelDelete) {
                    Text("Cancel", style = AeTheme.type.label)
                }
            },
        )
    }
    val status = ConnectionStatus.of(
        bridgeStatus(checking = state.loading, unreachable = state.unreachable),
        vpnConnected = true,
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
                    .padding(DesignTokens.Spacing.Space6.dp),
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
                    DesktopStatusIndicators(status)
                    TextButton(onClick = onRetryLoad, enabled = !state.loading) {
                        Text("Refresh", style = AeTheme.type.label)
                    }
                    TextButton(onClick = onOpenSettings) {
                        Text("Settings", style = AeTheme.type.label)
                    }
                }

                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    val sessions = state.sessions
                    val loadError = state.loadError
                    val createError = state.createError?.takeIf { !state.unreachable }
                    if (sessions == null) {
                        if (loadError != null) {
                            DesktopCenteredMessage {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                                ) {
                                    Text(
                                        loadError,
                                        style = AeTheme.type.body,
                                        color = AeTheme.colors.danger,
                                    )
                                    DesktopPrimaryButton(label = "Retry", onClick = onRetryLoad)
                                }
                            }
                        } else if (state.unreachable) {
                            DesktopCenteredMessage {
                                DesktopPrimaryButton(label = "Retry", onClick = onRetryLoad)
                            }
                        } else {
                            DesktopCenteredMessage { CircularProgressIndicator() }
                        }
                    } else if (state.creating) {
                        DesktopCreatingMessage()
                    } else if (sessions.isEmpty()) {
                        if (loadError != null) {
                            DesktopCenteredMessage {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                                ) {
                                    Text(
                                        loadError,
                                        style = AeTheme.type.body,
                                        color = AeTheme.colors.danger,
                                    )
                                    DesktopPrimaryButton(label = "Retry", onClick = onRetryLoad)
                                }
                            }
                        } else if (createError != null || state.unreachable) {
                            DesktopCenteredMessage {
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
                                    DesktopPrimaryButton(label = "Retry", onClick = onCreate)
                                }
                            }
                        } else if (state.createDirectly) {
                            DesktopCreatingMessage()
                        } else {
                            DesktopCenteredMessage { CircularProgressIndicator() }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                        ) {
                            loadError?.let { error ->
                                DesktopErrorRow(message = error, onAction = onRetryLoad)
                            }
                            createError?.let { error ->
                                DesktopErrorRow(
                                    message = error,
                                    actionLabel = "Create",
                                    onAction = onCreate,
                                )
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
                                    DesktopNewSessionRow(onClick = onCreate)
                                }
                                items(sessions, key = { it.id }) { session ->
                                    DesktopSessionRow(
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
private fun DesktopCreatingMessage() {
    DesktopCenteredMessage {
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
private fun DesktopNewSessionRow(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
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
private fun DesktopSessionRow(
    session: Session,
    deleting: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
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
                imageVector = AeDesktopIcons.session(session.kind),
                contentDescription = session.kind.wire,
                modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                tint = AeTheme.colors.inkMuted,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
            ) {
                Text(
                    session.title.ifBlank { "(untitled)" },
                    style = AeTheme.type.label,
                    color = AeTheme.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    latestMessagePreview(session.messages) ?: NO_MESSAGES_PREVIEW,
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onDelete, enabled = !deleting) {
                Text("Delete", style = AeTheme.type.label, color = AeTheme.colors.danger)
            }
        }
    }
}
