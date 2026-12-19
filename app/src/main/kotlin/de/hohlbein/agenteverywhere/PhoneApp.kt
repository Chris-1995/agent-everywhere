package de.hohlbein.agenteverywhere

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.sendReply
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PHONE_CHANNEL = "phone"
private const val PHONE_HISTORY_LIMIT = 50
private const val LOAD_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"
private const val CHAT_ERROR = "Could not reach the bridge"

@Composable
fun PhoneApp(client: BridgeClient) {
    var state by remember { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember { mutableStateOf<Session?>(null) }
    val scope = rememberCoroutineScope()

    val loadSessions: () -> Unit = {
        state = state.startLoad()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { client.sessions() }
            }
            state = result.fold(
                onSuccess = { state.loaded(it) },
                onFailure = { state.loadFailed(it.message ?: LOAD_ERROR) },
            )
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
                    state = state.createFailed(it.message ?: CREATE_ERROR)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        loadSessions()
    }

    LaunchedEffect(state.createDirectly) {
        if (state.createDirectly) createSession()
    }

    val session = openSession
    if (session != null) {
        PhoneChatScreen(
            session = session,
            client = client,
            onBack = {
                openSession = null
                loadSessions()
            },
        )
    } else {
        PhoneSessionsScreen(
            state = state,
            onRetryLoad = loadSessions,
            onCreate = createSession,
            onOpen = { openSession = it },
        )
    }
}

@Composable
private fun PhoneSessionsScreen(
    state: PhoneSessionsState,
    onRetryLoad: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (Session) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        val sessions = state.sessions
        val loadError = state.loadError
        val createError = state.createError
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
            } else {
                CenteredMessage { CircularProgressIndicator() }
            }
        } else if (state.creating) {
            CreatingMessage()
        } else if (sessions.isEmpty()) {
            if (createError != null) {
                CenteredMessage {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                    ) {
                        Text(
                            createError,
                            style = AeTheme.type.body,
                            color = AeTheme.colors.danger,
                        )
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

@Composable
private fun PhoneChatScreen(
    session: Session,
    client: BridgeClient,
    onBack: () -> Unit,
) {
    var messages by remember(session.id) { mutableStateOf<List<Message>?>(null) }
    var waiting by remember(session.id) { mutableStateOf(false) }
    var error by remember(session.id) { mutableStateOf<String?>(null) }
    var input by remember(session.id) { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(session.id) {
        focusRequester.requestFocus()
        val loaded = withContext(Dispatchers.IO) {
            runCatching { client.history(session.id, limit = PHONE_HISTORY_LIMIT) }
        }
        loaded.onSuccess {
            messages = it.takeLast(PHONE_HISTORY_LIMIT)
            error = null
        }.onFailure {
            messages = emptyList()
            error = it.message ?: CHAT_ERROR
        }
    }

    val send: () -> Unit = {
        if (!waiting && input.isNotBlank()) {
            val text = input
            input = ""
            waiting = true
            error = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { sendReply(client, session.id, text) }
                }
                result.onSuccess { reply ->
                    messages = (messages.orEmpty() + listOf(
                        reply.user,
                        Message("assistant", reply.answer, reply.time),
                    )).takeLast(PHONE_HISTORY_LIMIT)
                }.onFailure {
                    error = it.message ?: CHAT_ERROR
                    if (input.isBlank()) input = text
                }
                waiting = false
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(DesignTokens.Spacing.Space4.dp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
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
            }
            val loadedMessages = messages
            if (loadedMessages == null) {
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
                    items(loadedMessages) { message -> MessageRow(message) }
                }
            }
            error?.let { message ->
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
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    enabled = !waiting,
                    placeholder = { Text("Message", style = AeTheme.type.body) },
                    shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                    maxLines = 4,
                )
                Button(
                    onClick = send,
                    enabled = !waiting && input.isNotBlank(),
                    shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AeTheme.colors.primary,
                        contentColor = AeTheme.colors.onPrimary,
                        disabledContainerColor = AeTheme.colors.line,
                        disabledContentColor = AeTheme.colors.inkMuted,
                    ),
                ) {
                    if (waiting) {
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

@Composable
private fun MessageRow(message: Message) {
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
            Text(
                if (fromUser) "You" else "Agent",
                style = AeTheme.type.caption,
                color = AeTheme.colors.inkMuted,
            )
            Text(message.text, style = AeTheme.type.body, color = AeTheme.colors.ink)
        }
    }
}
