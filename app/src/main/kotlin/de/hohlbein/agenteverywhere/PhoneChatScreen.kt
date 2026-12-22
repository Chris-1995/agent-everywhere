package de.hohlbein.agenteverywhere

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.hohlbein.agenteverywhere.car.postAnswerNotification
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatCacheStore
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ModelRecentsStore
import de.hohlbein.agenteverywhere.shared.PageOverlayState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.syncChannel
import de.hohlbein.agenteverywhere.shared.ui.AeChatScreen
import de.hohlbein.agenteverywhere.shared.ui.AeTheme
import java.util.Locale

@Composable
fun PhoneChatScreen(
    session: Session,
    client: BridgeClient,
    vpnConnected: Boolean,
    onBack: () -> Unit,
    cache: ChatCacheStore? = null,
    modelRecents: ModelRecentsStore? = null,
) {
    var input by remember(session.id) { mutableStateOf("") }
    var overlay by remember(session.id) { mutableStateOf(PageOverlayState()) }
    val context = LocalContext.current
    val speech = rememberSpeechInput { recognized ->
        input = if (input.isBlank()) {
            recognized
        } else {
            input.trimEnd() + " " + recognized
        }
    }

    BackHandler(enabled = !overlay.isOpen, onBack = onBack)

    LaunchedEffect(session.id) {
        client.syncChannel(session.id, "phone")
    }

    AeChatScreen(
        session = session,
        client = client,
        input = input,
        onInputChange = { input = it },
        onBack = onBack,
        vpnConnected = vpnConnected,
        page = session.page,
        onPageClick = { page -> overlay = overlay.open(page) },
        focusInputOnOpen = true,
        inputAccessory = { ui ->
            MicButton(
                listening = speech.listening,
                enabled = speech.available && !ui.waiting,
                onClick = speech.onClick,
            )
        },
        onAssistantAnswer = { answer ->
            postAnswerNotification(
                context,
                session.id,
                session.title,
                answer,
                session.kind,
            )
        },
        cache = cache,
        modelRecents = modelRecents,
        onOpenLink = { url, inApp ->
            if (inApp && isWebLink(url)) {
                overlay = overlay.open(url)
            } else {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            }
        },
    )
    if (overlay.isOpen) {
        PageOverlay(
            page = overlay.page.orEmpty(),
            title = session.title.ifBlank { "Page" },
            onClose = { overlay = overlay.close() },
        )
    }
}

private fun isWebLink(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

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
