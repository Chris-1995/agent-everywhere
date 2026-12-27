package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.ACTIVITY_POLL_MS
import de.hohlbein.agenteverywhere.shared.ActivityState
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatCacheStore
import de.hohlbein.agenteverywhere.shared.ChatState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.InMemoryModelRecentsStore
import de.hohlbein.agenteverywhere.shared.LavishButtonPlacement
import de.hohlbein.agenteverywhere.shared.MarkdownControlEvent
import de.hohlbein.agenteverywhere.shared.MarkdownControlState
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.MessagePageButton
import de.hohlbein.agenteverywhere.shared.ModelPickerFlow
import de.hohlbein.agenteverywhere.shared.ModelRecentsStore
import de.hohlbein.agenteverywhere.shared.PendingMessage
import de.hohlbein.agenteverywhere.shared.PhoneChatUi
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.lavishButtonPlacement
import de.hohlbein.agenteverywhere.shared.lavishButtonsEnabled
import de.hohlbein.agenteverywhere.shared.lavishPages
import de.hohlbein.agenteverywhere.shared.markdownControlPrompt
import de.hohlbein.agenteverywhere.shared.messagePageButtons
import de.hohlbein.agenteverywhere.shared.messageSenderLabel
import de.hohlbein.agenteverywhere.shared.phoneChatMessages
import de.hohlbein.agenteverywhere.shared.phoneChatUi
import de.hohlbein.agenteverywhere.shared.restoreFailedSend
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AeChatScreen(
    session: Session,
    client: BridgeClient,
    input: String,
    onInputChange: (String) -> Unit,
    onBack: () -> Unit,
    vpnConnected: Boolean = true,
    onPageClick: ((url: String, title: String) -> Unit)? = null,
    focusInputOnOpen: Boolean = false,
    contentPadding: Dp = DesignTokens.Spacing.Space4.dp,
    inputAccessory: @Composable (PhoneChatUi) -> Unit = {},
    onAssistantAnswer: (Message) -> Unit = {},
    cache: ChatCacheStore? = null,
    onOpenLink: ((url: String, inApp: Boolean) -> Unit)? = null,
    modelRecents: ModelRecentsStore? = null,
    onControlEvent: ((MarkdownControlEvent) -> Unit)? = null,
) {
    val state = remember(session.id) { ChatState(client, session.id, cache) }
    var revision by remember(session.id) { mutableStateOf(0) }
    var loadInFlight by remember(session.id) { mutableStateOf(false) }
    var pullRefreshing by remember(session.id) { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    var pendingLink by remember(session.id) { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var pickerOpen by remember(session.id) { mutableStateOf(false) }
    var modelRevision by remember(session.id) { mutableStateOf(0) }
    val recentsStore = remember(session.id, modelRecents) {
        modelRecents ?: InMemoryModelRecentsStore()
    }
    val modelPicker = remember(session.id, client, recentsStore) {
        ModelPickerFlow(
            client = client,
            sessionId = session.id,
            scope = scope,
            recents = recentsStore,
            onChange = { modelRevision++ },
        )
    }
    val modelState = remember(modelRevision, modelPicker) { modelPicker.state }
    // Plain holder: a fast failed send must see the cleared field before recomposition runs.
    val draft = remember { InputDraft(input) }
    draft.value = input
    val updateInput: (String) -> Unit = { value ->
        draft.value = value
        onInputChange(value)
    }
    val currentOnAssistantAnswer by rememberUpdatedState(onAssistantAnswer)
    var fieldValue by remember(session.id) {
        mutableStateOf(TextFieldValue(input, selection = TextRange(input.length)))
    }
    fieldValue = composerFieldValue(fieldValue, input)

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
        if (focusInputOnOpen) focusRequester.requestFocus()
        load()
        modelPicker.load()
        state.refreshInbox()
        revision++
    }

    val turnRunning = remember(state, revision, loadInFlight) {
        state.waiting || state.pendingElsewhere
    }
    LaunchedEffect(session.id, turnRunning) {
        while (state.waiting || state.pendingElsewhere) {
            delay(ACTIVITY_POLL_MS)
            state.refreshPending()
            state.refreshInbox()
            revision++
        }
    }

    rememberReconnect(
        key = session.id,
        vpnConnected = vpnConnected,
        loaded = state.loaded,
        unreachable = state.unreachable || modelPicker.state.unreachable,
    ) {
        load()
        modelPicker.reloadIfNeeded()
    }

    LaunchedEffect(session.id, vpnConnected) {
        if (vpnConnected) modelPicker.reloadIfNeeded()
    }

    val messages = remember(state, state.messages, state.partialAnswer, state.waiting) {
        phoneChatMessages(state)
    }
    val ui = remember(state, messages, revision, loadInFlight, input, state.activity, state.pending) {
        phoneChatUi(messages, state, input)
    }
    val pageButtons = remember(ui.messages, session.pages, session.page) {
        messagePageButtons(ui.messages, session.lavishPages)
    }
    val pageButtonsEnabled = lavishButtonsEnabled(vpnConnected, ui.bridgeOffline)
    val listState = rememberLazyListState()
    val controlStates = remember(session.id) { mutableStateMapOf<String, MarkdownControlState>() }
    val imageCache = remember { AeMarkdownImageCache() }
    val messageKeys = remember(ui.messages) { messageItemKeys(ui.messages) }
    val newestMessageKey = ui.messages.lastOrNull()?.let(::messageControlStateKey)
    LaunchedEffect(session.id, ui.loading, newestMessageKey, ui.waiting) {
        if (!ui.loading && (newestMessageKey != null || ui.waiting)) {
            // The reversed LazyColumn keeps the newest message at the bottom; index 0
            // is the newest item, including when the IME changes the viewport height.
            // Only a new newest message scrolls, not older pages prepended at the top.
            listState.scrollToItem(0)
        }
    }
    val status = ConnectionStatus.of(
        bridgeStatus(
            checking = state.messages == null || state.reloading,
            unreachable = state.unreachable,
        ),
        vpnConnected,
    )
    val modelChipEnabled = vpnConnected && !ui.bridgeOffline && !modelState.unreachable

    val send: () -> Unit = {
        if (ui.canSend) {
            val text = input
            updateInput("")
            scope.launch {
                val handled = state.send(text) { revision++ }
                revision++
                if (handled && state.error != null) {
                    updateInput(restoreFailedSend(text, draft.value))
                } else if (handled) {
                    state.messages?.lastOrNull()
                        ?.takeIf { it.role == "assistant" && it.text.isNotBlank() }
                        ?.let { currentOnAssistantAnswer(it) }
                }
            }
        }
    }
    // Button presses from inline controls reach the agent as a chat message unless the
    // host supplies its own handler. The message carries the form state (selected radio
    // labels and text box values) plus the button label.
    val handleControlEvent: (MarkdownControlEvent, Message, MarkdownControlState) -> Unit = { event, message, controlState ->
        if (onControlEvent != null) {
            onControlEvent(event)
        } else if (event is MarkdownControlEvent.ButtonPressed) {
            val text = markdownControlPrompt(message.text, controlState, event.label).trim()
            if (text.isNotEmpty() && state.messages != null) {
                scope.launch {
                    val handled = state.send(text) { revision++ }
                    revision++
                    if (handled && state.error == null) {
                        state.messages?.lastOrNull()
                            ?.takeIf { it.role == "assistant" && it.text.isNotBlank() }
                            ?.let { currentOnAssistantAnswer(it) }
                    }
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
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("chat_back"),
                    ) {
                        Text("Back", style = AeTheme.type.label)
                    }
                    Icon(
                        imageVector = AeIcons.session(session.kind),
                        contentDescription = session.kind.wire,
                        modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                        tint = AeTheme.colors.inkMuted,
                    )
                    if (session.title.isNotBlank()) {
                        Text(
                            session.title,
                            modifier = Modifier.weight(1f),
                            style = AeTheme.type.headline,
                            color = AeTheme.colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    AeStatusIndicators(status)
                }
                if (ui.loading) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    val chatList: @Composable (Modifier) -> Unit = { listModifier ->
                        LazyColumn(
                            modifier = listModifier,
                            state = listState,
                            reverseLayout = true,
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
                            if (ui.activity != ActivityState.None) {
                                item { AeActivityBox(ui.activity) }
                            }
                            items(
                                items = messageKeys.withIndex().toList().asReversed(),
                                key = { it.value },
                            ) { entry ->
                                val message = ui.messages[entry.index]
                                val stateKey = entry.value
                                val controlState = controlStates[stateKey] ?: MarkdownControlState()
                                AeMessageRow(
                                    message = message,
                                    kind = session.kind,
                                    pageButtons = pageButtons.getOrElse(entry.index) { emptyList() },
                                    pageButtonsEnabled = pageButtonsEnabled,
                                    onPageClick = onPageClick,
                                    onLinkClick = { url -> pendingLink = url },
                                    controlState = controlState,
                                    imageCache = imageCache,
                                    onControlEvent = { event ->
                                        val current = controlStates[stateKey] ?: MarkdownControlState()
                                        val updated = current.apply(event)
                                        controlStates[stateKey] = updated
                                        handleControlEvent(event, message, updated)
                                    },
                                )
                            }
                            if (ui.messages.isNotEmpty() && !ui.hasMoreOlder && !ui.loadingOlder) {
                                item(key = "chat_start_of_session") {
                                    Text(
                                        "Start of session",
                                        modifier = Modifier.fillMaxWidth().testTag("chat_start_of_session"),
                                        style = AeTheme.type.caption,
                                        color = AeTheme.colors.inkMuted,
                                    )
                                }
                            }
                        }
                    }
                    if (ui.hasMoreOlder) {
                        PullToRefreshBox(
                            isRefreshing = ui.loadingOlder || pullRefreshing,
                            onRefresh = {
                                if (!pullRefreshing) {
                                    pullRefreshing = true
                                    scope.launch {
                                        state.loadOlder()
                                        revision++
                                        // Keep the indicator visible through at least one
                                        // composition frame; a fast page may finish before
                                        // the refresh state is ever observed.
                                        repeat(2) { withFrameNanos { } }
                                        pullRefreshing = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        ) {
                            chatList(Modifier.fillMaxSize())
                        }
                    } else {
                        chatList(Modifier.fillMaxWidth().weight(1f))
                    }
                }
                ui.error?.let { message ->
                    Text(message, style = AeTheme.type.body, color = AeTheme.colors.danger)
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    AeModelChip(
                        state = modelState,
                        enabled = modelChipEnabled,
                        onClick = { pickerOpen = true },
                    )
                }
                if (ui.pending.isNotEmpty()) {
                    PendingList(
                        items = ui.pending,
                        onEdit = { item ->
                            scope.launch {
                                if (state.cancelPending(item.id)) {
                                    updateInput(restoreFailedSend(item.text, draft.value))
                                    revision++
                                }
                            }
                        },
                        onCancel = { item ->
                            scope.launch {
                                state.cancelPending(item.id)
                                revision++
                            }
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    OutlinedTextField(
                        value = fieldValue,
                        onValueChange = { newValue ->
                            fieldValue = newValue
                            updateInput(newValue.text)
                        },
                        modifier = Modifier.weight(1f).focusRequester(focusRequester).testTag("chat_input"),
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
                    inputAccessory(ui)
                    Button(
                        onClick = send,
                        modifier = Modifier.testTag("chat_send"),
                        enabled = ui.canSend,
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AeTheme.colors.primary,
                            contentColor = AeTheme.colors.onPrimary,
                            disabledContainerColor = AeTheme.colors.line,
                            disabledContentColor = AeTheme.colors.inkMuted,
                        ),
                    ) {
                        Text("Send", style = AeTheme.type.label)
                    }
                }
            }
        }
    }
    if (pickerOpen) {
        AeModelPickerDialog(
            state = modelState,
            onDismiss = { pickerOpen = false },
            onRetry = { modelPicker.load() },
            onSelect = { model, variant ->
                modelPicker.select(model, variant) { ok ->
                    if (ok) pickerOpen = false
                }
            },
        )
    }
    pendingLink?.let { url ->
        AeLinkChooserDialog(
            url = url,
            onDismiss = { pendingLink = null },
            onOpenInApp = {
                pendingLink = null
                if (onOpenLink != null) {
                    onOpenLink(url, true)
                } else {
                    runCatching { uriHandler.openUri(url) }
                }
            },
            onOpenInBrowser = {
                pendingLink = null
                if (onOpenLink != null) {
                    onOpenLink(url, false)
                } else {
                    runCatching { uriHandler.openUri(url) }
                }
            },
        )
    }
}

/**
 * Keeps the selection from typing and paste while the text matches the hoisted String.
 * An external text change (send clearing the field, speech input, failed send restore)
 * moves the cursor to the end.
 */
internal fun composerFieldValue(current: TextFieldValue, input: String): TextFieldValue =
    if (current.text == input) {
        current
    } else {
        TextFieldValue(input, selection = TextRange(input.length))
    }

private class InputDraft(var value: String)

internal fun messageControlStateKey(message: Message): String =
    "${message.role}|${message.time}|${message.text.hashCode()}"

/**
 * Stable per-message keys in oldest-first order. An occurrence suffix separates
 * duplicates with the same role, time and text, counted from the oldest side so
 * prepending an older page never changes an existing message's key.
 */
internal fun messageItemKeys(messages: List<Message>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return messages.map { message ->
        val base = messageControlStateKey(message)
        val occurrence = seen[base] ?: 0
        seen[base] = occurrence + 1
        if (occurrence == 0) base else "$base#$occurrence"
    }
}

@Composable
private fun AeActivityBox(state: ActivityState) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("chat_activity"),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.surfaceSunken,
        contentColor = AeTheme.colors.ink,
    ) {
        when (state) {
            ActivityState.None -> {}
            ActivityState.Thinking -> Row(
                modifier = Modifier.padding(
                    horizontal = DesignTokens.Spacing.Space3.dp,
                    vertical = DesignTokens.Spacing.Space2.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
                    color = AeTheme.colors.inkMuted,
                    strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                )
                Text(
                    "Denkt nach…",
                    style = AeTheme.type.body,
                    color = AeTheme.colors.inkMuted,
                )
            }
            is ActivityState.Running -> Column(
                modifier = Modifier.padding(
                    horizontal = DesignTokens.Spacing.Space3.dp,
                    vertical = DesignTokens.Spacing.Space2.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
            ) {
                val activity = state.activity
                Text(
                    activity.title,
                    style = AeTheme.type.label,
                    color = AeTheme.colors.ink,
                )
                val input = activity.input.trim()
                if (input.isNotEmpty()) {
                    Text(
                        input,
                        style = AeTheme.type.mono,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PendingList(
    items: List<PendingMessage>,
    onEdit: (PendingMessage) -> Unit,
    onCancel: (PendingMessage) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Twenty pending messages must not push the composer off the screen.
            .heightIn(max = 200.dp)
            .verticalScroll(rememberScrollState())
            .testTag("chat_pending"),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
    ) {
        Text(
            "Pending · ${items.size}",
            style = AeTheme.type.caption,
            color = AeTheme.colors.inkMuted,
        )
        items.forEach { item ->
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("pending_row_${item.id}"),
                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                color = AeTheme.colors.surfaceSunken,
                contentColor = AeTheme.colors.ink,
            ) {
                Row(
                    modifier = Modifier.padding(
                        start = DesignTokens.Spacing.Space3.dp,
                        end = DesignTokens.Spacing.Space1.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    Text(
                        item.text,
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.body,
                        color = AeTheme.colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = { onEdit(item) },
                        modifier = Modifier.testTag("pending_edit_${item.id}"),
                    ) {
                        Text("Edit", style = AeTheme.type.label)
                    }
                    TextButton(
                        onClick = { onCancel(item) },
                        modifier = Modifier.testTag("pending_cancel_${item.id}"),
                    ) {
                        Text("Cancel", style = AeTheme.type.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun AeMessageRow(
    message: Message,
    kind: SessionKind,
    pageButtons: List<MessagePageButton>,
    pageButtonsEnabled: Boolean,
    onPageClick: ((url: String, title: String) -> Unit)?,
    onLinkClick: (String) -> Unit,
    controlState: MarkdownControlState,
    imageCache: AeMarkdownImageCache? = null,
    onControlEvent: ((MarkdownControlEvent) -> Unit)? = null,
) {
    val fromUser = message.role == "user"
    val bubble: @Composable (Modifier) -> Unit = { modifier ->
        Surface(
            modifier = modifier,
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
                        messageSenderLabel(message.role, message.agent, kind),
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
                AeMarkdown(
                    markdown = message.text,
                    onLinkClick = onLinkClick,
                    controlState = controlState,
                    onControlEvent = onControlEvent,
                    imageCache = imageCache,
                )
            }
        }
    }
    val pageClick = onPageClick
    if (pageButtons.isEmpty() || pageClick == null) {
        bubble(Modifier.fillMaxWidth())
    } else {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            when (lavishButtonPlacement(maxWidth.value)) {
                LavishButtonPlacement.Below -> Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    bubble(Modifier.fillMaxWidth())
                    AeMessagePageButtons(pageButtons, pageButtonsEnabled, pageClick)
                }
                LavishButtonPlacement.Beside -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    bubble(Modifier.weight(1f))
                    AeMessagePageButtons(pageButtons, pageButtonsEnabled, pageClick)
                }
            }
        }
    }
}

@Composable
private fun AeMessagePageButtons(
    pages: List<MessagePageButton>,
    enabled: Boolean,
    onPageClick: (url: String, title: String) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        pages.forEach { page ->
            OutlinedButton(
                onClick = { onPageClick(page.url, page.title) },
                enabled = enabled,
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .testTag("message_page_${page.url}"),
                shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                contentPadding = PaddingValues(
                    horizontal = DesignTokens.Spacing.Space3.dp,
                    vertical = DesignTokens.Spacing.Space2.dp,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = AeTheme.colors.primarySoft,
                    contentColor = AeTheme.colors.primary,
                    disabledContainerColor = AeTheme.colors.surfaceSunken,
                    disabledContentColor = AeTheme.colors.inkMuted,
                ),
            ) {
                Icon(
                    imageVector = AeIcons.Page,
                    contentDescription = "Lavish page",
                    modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
                    tint = LocalContentColor.current,
                )
                Spacer(Modifier.width(DesignTokens.Spacing.Space2.dp))
                Text(
                    page.title,
                    style = AeTheme.type.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
