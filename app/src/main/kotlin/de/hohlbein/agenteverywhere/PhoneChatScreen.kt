package de.hohlbein.agenteverywhere

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.PageOverlayState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.phoneChatUi
import de.hohlbein.agenteverywhere.shared.restoreFailedSend
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun PhoneChatScreen(
    session: Session,
    client: BridgeClient,
    onBack: () -> Unit,
) {
    val state = remember(session.id) { ChatState(client, session.id) }
    var revision by remember(session.id) { mutableStateOf(0) }
    var input by remember(session.id) { mutableStateOf("") }
    var overlay by remember(session.id) { mutableStateOf(PageOverlayState()) }
    var loadInFlight by remember(session.id) { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val load: () -> Unit = {
        if (!loadInFlight) {
            loadInFlight = true
            scope.launch {
                state.load()
                loadInFlight = false
                revision++
            }
        }
    }

    LaunchedEffect(session.id) {
        focusRequester.requestFocus()
        load()
    }

    DisposableEffect(session.id) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun changed() {
                scope.launch {
                    val connected = vpnConnected(connectivity)
                    if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) {
                        load()
                    }
                    revision++
                }
            }

            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) = changed()
        }
        runCatching { connectivity?.registerDefaultNetworkCallback(callback) }
        onDispose {
            runCatching { connectivity?.unregisterNetworkCallback(callback) }
        }
    }

    val ui = remember(revision, input, session.page) {
        phoneChatUi(state, input, session.page)
    }
    val speech = rememberSpeechInput { recognized ->
        input = if (input.isBlank()) {
            recognized
        } else {
            input.trimEnd() + " " + recognized
        }
    }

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

    BackHandler(enabled = !overlay.isOpen, onBack = onBack)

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
            ui.page?.let { page ->
                PageLinkRow(onClick = { overlay = overlay.open(page) })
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
                    items(ui.messages) { message -> MessageRow(message) }
                    if (ui.waiting) {
                        item { WaitingRow() }
                    }
                }
            }
            if (ui.bridgeOffline) {
                Text(
                    ConnectionStatus.BRIDGE_OFFLINE,
                    style = AeTheme.type.label,
                    color = AeTheme.colors.danger,
                )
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
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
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
                MicButton(
                    listening = speech.listening,
                    enabled = speech.available && !ui.waiting,
                    onClick = speech.onClick,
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
    if (overlay.isOpen) {
        PageOverlay(
            page = overlay.page.orEmpty(),
            title = session.title.ifBlank { "Page" },
            onClose = { overlay = overlay.close() },
        )
    }
}

private fun vpnConnected(connectivity: ConnectivityManager?): Boolean {
    val network = connectivity?.activeNetwork ?: return false
    val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}

@Composable
private fun PageLinkRow(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.primarySoft,
        contentColor = AeTheme.colors.primary,
    ) {
        Text(
            "Open page",
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            style = AeTheme.type.label,
        )
    }
}

@Composable
private fun WaitingRow() {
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

private fun formatTime(epochMillis: Long): String =
    DateTimeFormatter.ofPattern("HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMillis))

@Composable
private fun MicButton(
    listening: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(DesignTokens.Spacing.Space12.dp),
        contentPadding = PaddingValues(DesignTokens.Spacing.Space1.dp),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = AeTheme.colors.ink,
            disabledContentColor = AeTheme.colors.inkMuted,
        ),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_mic),
            contentDescription = if (listening) "Stop voice input" else "Voice input",
            modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
            tint = if (listening) AeTheme.colors.primary else LocalContentColor.current,
        )
    }
}

private data class SpeechInput(
    val available: Boolean,
    val listening: Boolean,
    val onClick: () -> Unit,
)

@Composable
private fun rememberSpeechInput(onRecognized: (String) -> Unit): SpeechInput {
    val context = LocalContext.current
    val currentOnRecognized by rememberUpdatedState(onRecognized)
    var listening by remember { mutableStateOf(false) }
    val recognizer = remember {
        // On-device only: the default recognizer sends audio to the cloud when the
        // offline model is missing, even with EXTRA_PREFER_OFFLINE set.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
                .getOrDefault(false)
        ) {
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
        } else {
            null
        }
    }
    val listener = remember {
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                listening = true
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                listening = false
            }

            override fun onError(error: Int) {
                listening = false
            }

            override fun onResults(results: Bundle?) {
                listening = false
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank()) currentOnRecognized(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }

    DisposableEffect(recognizer, listener) {
        recognizer?.setRecognitionListener(listener)
        onDispose {
            listening = false
            runCatching { recognizer?.destroy() }
        }
    }

    val startListening: () -> Unit = {
        val active = recognizer
        if (active != null) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            runCatching { active.startListening(intent) }
                .onSuccess { listening = true }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startListening()
    }
    val onClick: () -> Unit = {
        val active = recognizer
        if (active != null) {
            if (listening) {
                runCatching { active.stopListening() }
                listening = false
            } else if (
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startListening()
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    return SpeechInput(
        available = recognizer != null,
        listening = listening,
        onClick = onClick,
    )
}

@Composable
private fun PageOverlay(
    page: String,
    title: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val webView = remember(page) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            val trimmed = page.trimStart()
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                loadUrl(trimmed)
            } else {
                loadDataWithBaseURL(null, page, "text/html", "UTF-8", null)
            }
        }
    }
    DisposableEffect(webView) {
        onDispose { webView.destroy() }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = DesignTokens.Spacing.Space4.dp,
                            vertical = DesignTokens.Spacing.Space2.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                ) {
                    Text(
                        title,
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.headline,
                        color = AeTheme.colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = onClose) {
                        Text("Close", style = AeTheme.type.label)
                    }
                }
                AndroidView(
                    factory = { webView },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}
