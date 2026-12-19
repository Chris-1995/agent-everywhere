package de.hohlbein.agenteverywhere

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.iconRes
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import de.hohlbein.agenteverywhere.shared.latestMessagePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PHONE_CHANNEL = "phone"
private const val SESSION_LIMIT = 10
private const val HISTORY_LIMIT = 5
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"
private const val DELETE_ERROR = "Could not delete the session"

@Composable
fun PhoneApp(
    client: BridgeClient,
    initialSession: Session? = null,
    openRequest: Int = 0,
) {
    var state by remember { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember { mutableStateOf(initialSession) }
    var loadInFlight by remember { mutableStateOf(false) }
    var reloadPending by remember { mutableStateOf(false) }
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
                            client.sessionsWithMessages(limit = SESSION_LIMIT, historyLimit = HISTORY_LIMIT)
                        }
                    }
                    // A reload queued during this load (for example after a delete) makes this
                    // response stale, so discard it and fetch the list again.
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
                        client.createSession(title = "", channel = PHONE_CHANNEL)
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

    val vpnConnected = rememberVpnConnection()
    rememberVpnReconnect(
        vpnConnected = vpnConnected,
        loaded = state.loaded,
        unreachable = state.unreachable,
    ) { loadSessions() }

    LaunchedEffect(Unit) {
        loadSessions()
    }

    LaunchedEffect(openRequest) {
        if (initialSession != null) openSession = initialSession
    }

    LaunchedEffect(state.createDirectly, openSession == null) {
        if (state.createDirectly && openSession == null) createSession()
    }

    val session = openSession
    if (session != null) {
        val backToList = {
            openSession = null
            loadSessions()
        }
        if (session.kind == SessionKind.DECISION) {
            DecisionPage(
                sessionId = session.id,
                client = client,
                onBack = backToList,
            )
        } else {
            PhoneChatScreen(
                session = session,
                client = client,
                vpnConnected = vpnConnected,
                onBack = backToList,
            )
        }
    } else {
        PhoneSessionsScreen(
            state = state,
            vpnConnected = vpnConnected,
            onRetryLoad = loadSessions,
            onCreate = createSession,
            onOpen = { openSession = it },
            onRequestDelete = requestDelete,
            onConfirmDelete = confirmDelete,
            onCancelDelete = cancelDelete,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneSessionsScreen(
    state: PhoneSessionsState,
    vpnConnected: Boolean,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
    onRequestDelete: (Session) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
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
                TextButton(
                    onClick = onConfirmDelete,
                    modifier = Modifier.testTag("delete_confirm"),
                ) {
                    Text("Delete", style = AeTheme.type.label, color = AeTheme.colors.danger)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelDelete,
                    modifier = Modifier.testTag("delete_cancel"),
                ) {
                    Text("Cancel", style = AeTheme.type.label)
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            PhoneStatusIndicators(
                status = status,
                modifier = Modifier.padding(
                    start = DesignTokens.Spacing.Space4.dp,
                    end = DesignTokens.Spacing.Space4.dp,
                    top = DesignTokens.Spacing.Space4.dp,
                ),
            )
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val sessions = state.sessions
                val loadError = state.loadError
                val createError = state.createError?.takeIf { !state.unreachable }
                if (sessions == null) {
                    if (loadError != null) {
                        CenteredMessage {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                            ) {
                                Text(
                                    loadError,
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                                PrimaryButton(label = "Retry", onClick = onRetryLoad)
                            }
                        }
                    } else if (state.unreachable) {
                        CenteredMessage {
                            PrimaryButton(label = "Retry", onClick = onRetryLoad)
                        }
                    } else {
                        CenteredMessage { CircularProgressIndicator() }
                    }
                } else if (state.creating) {
                    CreatingMessage()
                } else if (sessions.isEmpty()) {
                    if (loadError != null) {
                        CenteredMessage {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                            ) {
                                Text(
                                    loadError,
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                                PrimaryButton(label = "Retry", onClick = onRetryLoad)
                            }
                        }
                    } else if (createError != null || state.unreachable) {
                        CenteredMessage {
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
                                PrimaryButton(label = "Retry", onClick = onCreate)
                            }
                        }
                    } else if (state.createDirectly) {
                        CreatingMessage()
                    } else {
                        CenteredMessage { CircularProgressIndicator() }
                    }
                } else {
                    PullToRefreshBox(
                        isRefreshing = state.loading,
                        onRefresh = onRetryLoad,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(DesignTokens.Spacing.Space4.dp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                        ) {
                            Text("Sessions", style = AeTheme.type.title, color = AeTheme.colors.ink)
                            loadError?.let { error ->
                                ErrorRow(message = error, onClick = onRetryLoad)
                            }
                            createError?.let { error ->
                                ErrorRow(message = error, onClick = onCreate)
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
                                    NewSessionRow(onClick = onCreate)
                                }
                                items(sessions, key = { it.id }) { session ->
                                    SessionRow(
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
private fun ErrorRow(message: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f),
            style = AeTheme.type.body,
            color = AeTheme.colors.danger,
        )
        TextButton(onClick = onClick) {
            Text("Retry", style = AeTheme.type.label)
        }
    }
}

@Composable
private fun CreatingMessage() {
    CenteredMessage {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            CircularProgressIndicator()
            Text("Creating session", style = AeTheme.type.body, color = AeTheme.colors.inkMuted)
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
private fun PrimaryButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = AeTheme.colors.primary,
            contentColor = AeTheme.colors.onPrimary,
        ),
    ) {
        Text(label, style = AeTheme.type.label)
    }
}

@Composable
private fun NewSessionRow(onClick: () -> Unit) {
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
private fun SessionRow(
    session: Session,
    deleting: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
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
            Icon(
                painter = painterResource(session.kind.iconRes()),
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
            TextButton(
                onClick = onDelete,
                modifier = Modifier.testTag("session_delete_${session.id}"),
                enabled = !deleting,
            ) {
                Text("Delete", style = AeTheme.type.label, color = AeTheme.colors.danger)
            }
        }
    }
}
