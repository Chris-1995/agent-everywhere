package de.hohlbein.agenteverywhere.car

import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.SessionsFlow
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.debugBridgeUrl
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.SessionKind
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(
        debugBridgeUrl(carContext) ?: DEFAULT_BRIDGE_URL,
    ),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var state = PhoneSessionsState()
    private val chatCache by lazy {
        FileChatCacheStore(File(carContext.filesDir, "chat-cache").toPath())
    }
    private val localList by lazy {
        FileChatListStore(File(carContext.filesDir, "local-chats.json").toPath())
    }
    private val flow = SessionsFlow(
        client = client,
        channel = CAR_CHANNEL,
        device = CAR_DEVICE,
        scope = scope,
        onState = {
            state = it
            invalidate()
        },
        onOpen = ::showSession,
        cache = chatCache,
        localList = localList,
        agent = CAR_AGENT,
    )
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) {
                flow.load()
            }
            invalidate()
        }
    }

    init {
        // At the root of the stack the default back behavior (ScreenManager.pop) does
        // nothing, so BACK leaves the car app instead. A pending delete takes back first.
        carContext.onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (state.pendingDeleteId != null) {
                        flow.cancelDelete()
                    } else {
                        carContext.finishCarApp()
                    }
                }
            },
        )
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> flow.load()
                    Lifecycle.Event.ON_DESTROY -> {
                        vpn.stop()
                        scope.cancel()
                    }
                    else -> Unit
                }
            }
        })
        vpn.start()
        flow.load()
    }

    private fun showSession(session: BridgeSession) {
        if (session.kind == SessionKind.DECISION) {
            screenManager.push(
                DecisionScreen(carContext, session, onClosed = flow::load),
            )
        } else {
            screenManager.push(ChatScreen(carContext, session))
        }
    }

    private fun openAddExisting() {
        screenManager.push(
            AddExistingScreen(
                carContext = carContext,
                client = client,
                onSelected = ::addExisting,
            ),
        )
    }

    private fun addExisting(session: BridgeSession) {
        // The picker closes so back from the opened session returns to the session list.
        screenManager.pop()
        flow.addExisting(session)
    }

    override fun onGetTemplate(): Template {
        val status = ConnectionStatus.of(
            bridgeStatus(
                checking = state.sessions == null,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )
        val pending = CarSessionsState.of(state).pendingDelete
        if (pending != null) {
            return buildDeleteConfirmationTemplate(
                session = pending,
                status = status,
                onConfirm = flow::confirmDelete,
                onCancel = flow::cancelDelete,
                context = carContext,
            )
        }
        return buildSessionListTemplate(
            sessions = state.sessions.orEmpty(),
            loading = state.sessions == null,
            error = state.loadError,
            onRetry = flow::load,
            status = status,
            creating = state.creating,
            createError = state.createError,
            onCreate = flow::create,
            onAddExisting = ::openAddExisting,
            onSelected = flow::open,
            onDelete = { flow.requestDelete(it.id) },
            context = carContext,
            notificationsEnabled = notificationsAllowed(carContext),
        )
    }
}
