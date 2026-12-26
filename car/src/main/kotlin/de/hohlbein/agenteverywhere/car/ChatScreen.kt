package de.hohlbein.agenteverywhere.car

import android.Manifest
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.media.CarAudioRecord
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.ACTIVITY_POLL_MS
import de.hohlbein.agenteverywhere.shared.AudioSendResult
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.CHAT_HISTORY_LIMIT
import de.hohlbein.agenteverywhere.shared.ChatState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileModelRecentsStore
import de.hohlbein.agenteverywhere.shared.ModelPickerFlow
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.modelChipLabel
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.syncChannel
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatScreen(
    carContext: CarContext,
    private val session: BridgeSession,
    private val client: BridgeClient = HttpBridgeClient(),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val chatCache by lazy {
        FileChatCacheStore(File(carContext.filesDir, "chat-cache").toPath())
    }
    private val state = ChatState(
        client,
        session.id,
        cache = chatCache,
        historyLimit = CHAT_HISTORY_LIMIT,
    )
    private val modelRecents by lazy {
        FileModelRecentsStore(File(carContext.filesDir, "model-recents.json").toPath())
    }
    private val modelPicker = ModelPickerFlow(
        client = client,
        sessionId = session.id,
        scope = scope,
        recents = modelRecents,
        onChange = { invalidate() },
    )
    private var loadInFlight = false
    private var pendingPoll: Job? = null
    private val voice = CarVoiceRecorder()
    private var audioRecord: CarAudioRecord? = null
    private var recordingJob: Job? = null
    private var recordingBuffer: ByteArrayOutputStream? = null
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) load()
            if (connected) modelPicker.reloadIfNeeded()
            invalidate()
        }
    }

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> invalidate()
                    Lifecycle.Event.ON_DESTROY -> {
                        stopRecordingCapture(discard = true)
                        vpn.stop()
                        scope.cancel()
                    }
                    else -> Unit
                }
            }
        })
        vpn.start()
        scope.launch {
            modelPicker.load()
            client.syncChannel(session.id, "car")
            load()
            invalidate()
        }
    }

    private suspend fun load() {
        if (loadInFlight) return
        loadInFlight = true
        state.load()
        loadInFlight = false
        followPendingTurn()
    }

    private fun loadOlder() {
        if (state.loadingOlder || !state.hasMoreOlder) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            state.loadOlder()
            invalidate()
        }
        invalidate()
    }

    private fun openHistory() {
        screenManager.push(ChatHistoryScreen(carContext, session, state))
    }

    private fun openPage() {
        val url = latestPageButton(session, state.messages.orEmpty())?.url ?: return
        screenManager.push(CarPageScreen(carContext, session, client, pageUrl = url))
    }

    private fun openModel() {
        screenManager.push(ModelPickerScreen(carContext, modelPicker))
    }

    private fun followPendingTurn() {
        if (!state.pendingElsewhere || pendingPoll?.isActive == true) return
        pendingPoll = scope.launch {
            while (state.pendingElsewhere) {
                delay(ACTIVITY_POLL_MS)
                state.refreshPending()
                invalidate()
            }
        }
    }

    private fun reply(text: String) {
        scope.launch {
            val handled = state.send(text, ::invalidate)
            followPendingTurn()
            if (!handled) {
                if (state.waiting && text.isNotBlank()) {
                    postReplyFailureNotification(
                        carContext,
                        session.id,
                        sessionTitle(session.title),
                        "A turn is already running",
                        text,
                        session.kind,
                    )
                }
            } else if (state.error == null) {
                state.messages?.lastOrNull()
                    ?.takeIf { it.role == "assistant" }
                    ?.let {
                        postAnswerNotification(
                            carContext,
                            session.id,
                            sessionTitle(session.title),
                            it,
                            session.kind,
                        )
                    }
            }
        }
    }

    private fun onVoiceAction() {
        when (voice.state.phase) {
            CarVoicePhase.RECORDING -> stopAndSend()
            CarVoicePhase.TRANSCRIBING -> Unit
            CarVoicePhase.ERROR -> {
                val pcm = voice.state.recordedPcm
                if (pcm != null && pcm.isNotEmpty()) uploadVoice(voice.retry() ?: return) else startRecording()
            }
            CarVoicePhase.IDLE -> startRecording()
        }
    }

    private fun startRecording() {
        if (state.loading || state.waiting) return
        if (carContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Parked-safe path: user initiated the recording action.
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { granted, _ ->
                if (granted.contains(Manifest.permission.RECORD_AUDIO)) {
                    startRecordingGranted()
                } else {
                    voice.permissionDenied()
                    invalidate()
                }
            }
            return
        }
        startRecordingGranted()
    }

    private fun startRecordingGranted() {
        if (!voice.start()) return
        val record = try {
            CarAudioRecord.create(carContext)
        } catch (e: Exception) {
            voice.failed(e.message ?: "Could not start recording", keepForRetry = false)
            invalidate()
            return
        }
        val started = try {
            record.startRecording()
        } catch (e: Exception) {
            runCatching { record.stopRecording() }
            voice.failed(e.message ?: "Could not start recording", keepForRetry = false)
            invalidate()
            return
        }
        if (!started) {
            runCatching { record.stopRecording() }
            voice.failed("Could not start recording", keepForRetry = false)
            invalidate()
            return
        }
        val buffer = ByteArrayOutputStream()
        audioRecord = record
        recordingBuffer = buffer
        recordingJob = scope.launch(Dispatchers.IO) {
            val chunk = ByteArray(4096)
            while (isActive && voice.state.phase == CarVoicePhase.RECORDING) {
                val read = try {
                    record.read(chunk, 0, chunk.size)
                } catch (_: Exception) {
                    -1
                }
                when {
                    read > 0 -> buffer.write(chunk, 0, read)
                    read < 0 -> break
                    else -> delay(50)
                }
            }
            if (audioRecord === record && voice.state.phase == CarVoicePhase.RECORDING) {
                audioRecord = null
                recordingBuffer = null
                recordingJob = null
                runCatching { record.stopRecording() }
                withContext(Dispatchers.Main) {
                    voice.captureEnded()
                    invalidate()
                }
            }
        }
        invalidate()
    }

    private fun stopAndSend() {
        val record = audioRecord ?: return
        val buffer = recordingBuffer ?: return
        val job = recordingJob
        audioRecord = null
        recordingBuffer = null
        recordingJob = null
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { record.stopRecording() }
                job?.join()
            }
            val pcm = buffer.toByteArray()
            val toSend = voice.stop(pcm)
            if (toSend == null) {
                invalidate()
                return@launch
            }
            invalidate()
            uploadVoice(toSend)
        }
    }

    private fun discardVoice() {
        voice.discard()
        invalidate()
    }

    /** Stops capture; when [discard] is true the bytes are dropped. */
    private fun stopRecordingCapture(discard: Boolean): ByteArray? {
        val record = audioRecord ?: return null
        val buffer = recordingBuffer
        val job = recordingJob
        audioRecord = null
        recordingBuffer = null
        recordingJob = null
        runCatching { record.stopRecording() }
        job?.cancel()
        if (discard) {
            voice.discard()
            return null
        }
        return buffer?.toByteArray()
    }

    private fun uploadVoice(pcm: ByteArray) {
        scope.launch {
            when (state.sendAudio(pcm, ::invalidate)) {
                AudioSendResult.SENT -> {
                    followPendingTurn()
                    voice.sent()
                    state.messages?.lastOrNull()
                        ?.takeIf { it.role == "assistant" }
                        ?.let {
                            postAnswerNotification(
                                carContext,
                                session.id,
                                sessionTitle(session.title),
                                it,
                                session.kind,
                            )
                        }
                }
                AudioSendResult.FAILED -> {
                    followPendingTurn()
                    // Keep the recording for retry on upload/network/transcription errors.
                    voice.failed(
                        state.error ?: "Could not send voice message",
                        keepForRetry = true,
                    )
                }
                AudioSendResult.REFUSED -> {
                    // A turn started elsewhere while recording; keep the PCM retryable.
                    voice.failed(
                        state.error ?: "A turn is already running",
                        keepForRetry = true,
                    )
                }
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val status = ConnectionStatus.of(
            bridgeStatus(checking = state.messages == null || state.reloading, unreachable = state.unreachable),
            vpn.connected,
        )
        val page = latestPageButton(session, state.messages.orEmpty())
        return buildChatTemplate(
            sessionId = session.id,
            title = session.title,
            messages = state.messages.orEmpty(),
            loading = state.messages == null || state.reloading,
            error = state.error,
            onReply = ::reply,
            kind = session.kind,
            context = carContext,
            status = status,
            activity = state.activityState,
            hasMoreOlder = state.hasMoreOlder,
            loadingOlder = state.loadingOlder,
            onLoadOlder = ::loadOlder,
            onOpenHistory = ::openHistory,
            pageTitle = page?.title,
            onOpenPage = ::openPage,
            modelLabel = modelChipLabel(
                modelPicker.state.current,
                modelPicker.state.models,
                modelPicker.state.loading,
            ),
            onOpenModel = ::openModel,
            voice = voice.state,
            onVoice = ::onVoiceAction,
            onDiscardVoice = ::discardVoice,
        )
    }
}
