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
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.car.VisibleChat
import de.hohlbein.agenteverywhere.car.postAnswerAndRemember
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatCacheStore
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ModelRecentsStore
import de.hohlbein.agenteverywhere.shared.PAGE_LOAD_ERROR
import de.hohlbein.agenteverywhere.shared.PageOverlayState
import de.hohlbein.agenteverywhere.shared.PageOverlayStatus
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

    // The background answer watch keeps this chat's cards on the quiet channel. The
    // composition outlives Home or a locked screen, so the flag follows the lifecycle.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, session.id) {
        val observer = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> VisibleChat.phoneSessionId = session.id
                    Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY ->
                        if (VisibleChat.phoneSessionId == session.id) VisibleChat.phoneSessionId = null
                    else -> Unit
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (VisibleChat.phoneSessionId == session.id) VisibleChat.phoneSessionId = null
        }
    }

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
        onPageClick = { url, title -> overlay = overlay.open(url, title) },
        focusInputOnOpen = true,
        inputAccessory = { ui ->
            MicButton(
                listening = speech.listening,
                enabled = speech.available && !ui.waiting,
                onClick = speech.onClick,
            )
        },
        onAssistantAnswer = { answer ->
            postAnswerAndRemember(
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
                overlay = overlay.open(url, session.title)
            } else {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            }
        },
    )
    if (overlay.isOpen) {
        PageOverlay(
            state = overlay,
            onLoaded = { overlay = overlay.loaded() },
            onFailed = { message -> overlay = overlay.failed(message) },
            onRetry = { overlay = overlay.retry() },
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
    state: PageOverlayState,
    onLoaded: () -> Unit,
    onFailed: (String?) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val page = state.page.orEmpty()
    val currentOnLoaded = rememberUpdatedState(onLoaded)
    val currentOnFailed = rememberUpdatedState(onFailed)
    var loadFailed by remember(page) { mutableStateOf(false) }
    val webView = remember(page) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!loadFailed) currentOnLoaded.value.invoke()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request != null && !request.isForMainFrame) return
                    loadFailed = true
                    currentOnFailed.value.invoke(error?.description?.toString())
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request != null && !request.isForMainFrame) return
                    loadFailed = true
                    currentOnFailed.value.invoke("HTTP ${errorResponse?.statusCode}")
                }
            }
            loadPage(this, page)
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
                        state.title.ifBlank { "Page" },
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.headline,
                        color = AeTheme.colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("page_close"),
                    ) {
                        Text("Close", style = AeTheme.type.label)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("page_overlay"),
                ) {
                    AndroidView(
                        factory = { webView },
                        modifier = Modifier.fillMaxSize(),
                    )
                    when (state.status) {
                        PageOverlayStatus.Loading -> Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(AeTheme.colors.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.testTag("page_loading"),
                                color = AeTheme.colors.primary,
                            )
                        }
                        PageOverlayStatus.Failed -> Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(AeTheme.colors.surface),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                modifier = Modifier
                                    .padding(DesignTokens.Spacing.Space6.dp)
                                    .testTag("page_error"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(
                                    DesignTokens.Spacing.Space3.dp,
                                ),
                            ) {
                                Text(
                                    state.error ?: PAGE_LOAD_ERROR,
                                    style = AeTheme.type.body,
                                    color = AeTheme.colors.danger,
                                )
                                TextButton(
                                    onClick = {
                                        loadFailed = false
                                        onRetry()
                                        loadPage(webView, page)
                                    },
                                    modifier = Modifier.testTag("page_retry"),
                                ) {
                                    Text("Retry", style = AeTheme.type.label)
                                }
                            }
                        }
                        PageOverlayStatus.Loaded -> Unit
                    }
                }
            }
        }
    }
}

private fun loadPage(webView: WebView, page: String) {
    val trimmed = page.trimStart()
    if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
        webView.loadUrl(trimmed)
    } else {
        webView.loadDataWithBaseURL(null, page, "text/html", "UTF-8", null)
    }
}
