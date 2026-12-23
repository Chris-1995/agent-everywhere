package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.ACTIVITY_POLL_MS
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
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
                    Lifecycle.Event.ON_START -> {
                        VisibleChat.carSessionId = session.id
                        invalidate()
                    }
                    Lifecycle.Event.ON_STOP -> {
                        if (VisibleChat.carSessionId == session.id) VisibleChat.carSessionId = null
                    }
                    Lifecycle.Event.ON_DESTROY -> {
                        if (VisibleChat.carSessionId == session.id) VisibleChat.carSessionId = null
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
                        postAnswerAndRemember(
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
        )
    }
}
