package de.hohlbein.agenteverywhere

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PHONE_CHANNEL = "phone"
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"

@Composable
fun PhoneApp(client: BridgeClient) {
    var state by remember { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember { mutableStateOf<Session?>(null) }
    var loadInFlight by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val loadSessions: () -> Unit = {
        if (!loadInFlight) {
            loadInFlight = true
            state = state.startLoad()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { client.sessions() }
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

    val vpnConnected = rememberVpnConnection()

    LaunchedEffect(Unit) {
        loadSessions()
    }

    var vpnInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(vpnConnected) {
        if (!vpnInitialized) {
            vpnInitialized = true
        } else if (
            vpnConnected &&
            shouldReloadOnVpnReconnect(true, state.loaded, state.unreachable)
        ) {
            loadSessions()
        }
    }

    LaunchedEffect(state.createDirectly) {
        if (state.createDirectly) createSession()
    }

    val session = openSession
    if (session != null) {
        PhoneChatScreen(
            session = session,
            client = client,
            vpnConnected = vpnConnected,
            onBack = {
                openSession = null
                loadSessions()
            },
        )
    } else {
        PhoneSessionsScreen(
            state = state,
            vpnConnected = vpnConnected,
            onRetryLoad = loadSessions,
            onCreate = createSession,
            onOpen = { openSession = it },
        )
    }
}

@Composable
private fun PhoneSessionsScreen(
    state: PhoneSessionsState,
    vpnConnected: Boolean,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
) {
    val status = ConnectionStatus.of(
        bridgeStatus(checking = state.loading, unreachable = state.unreachable),
        vpnConnected,
    )
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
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
                    if (createError != null || state.unreachable) {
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
                    } else {
                        CreatingMessage()
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(DesignTokens.Spacing.Space4.dp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                    ) {
                        Text("Sessions", style = AeTheme.type.title, color = AeTheme.colors.ink)
                        createError?.let { error ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                            ) {
                                Text(
                                    error,
                                    modifier = Modifier.weight(1f),
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                                TextButton(onClick = onCreate) {
                                    Text("Retry", style = AeTheme.type.label)
                                }
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                        ) {
                            item {
                                NewSessionRow(onClick = onCreate)
                            }
                            items(sessions, key = { it.id }) { session ->
                                SessionRow(session = session, onClick = { onOpen(session) })
                            }
                        }
                    }
                }
            }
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
private fun SessionRow(session: Session, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.surfaceRaised,
        contentColor = AeTheme.colors.ink,
    ) {
        Text(
            session.title.ifBlank { "(untitled)" },
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            style = AeTheme.type.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
