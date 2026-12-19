package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import de.hohlbein.agenteverywhere.shared.SessionKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FALLBACK_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var state = CarSessionsState()
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch(Dispatchers.Main) {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) reload()
            invalidate()
        }
    }

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> reload()
                    Lifecycle.Event.ON_DESTROY -> {
                        vpn.stop()
                        scope.cancel()
                    }
                    else -> Unit
                }
            }
        })
        vpn.start()
        reload()
    }

    private fun reload() {
        if (state.loading || state.creating) return
        state = state.loadStarted()
        scope.launch {
            val result = runCatching {
                client.sessionsWithMessages(limit = 10, historyLimit = 5)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { sessions ->
                    val next = state.loaded(sessions)
                    state = next
                    if (next.createDirectly) create() else invalidate()
                }.onFailure {
                    val unreachable = it.isBridgeUnreachable()
                    state = state.loadFailed(it.message ?: FALLBACK_ERROR, unreachable)
                    invalidate()
                }
            }
        }
    }

    private fun create() {
        if (state.creating) return
        state = state.startCreate()
        invalidate()
        scope.launch {
            val result = runCatching { createCarSession(client) }
            withContext(Dispatchers.Main) {
                result.onSuccess { id ->
                    val session = BridgeSession(id = id, title = "")
                    state = state.created(session)
                    invalidate()
                    screenManager.push(ChatScreen(carContext, session))
                }.onFailure {
                    val unreachable = it.isBridgeUnreachable()
                    state = state.createFailed(it.message ?: CREATE_ERROR, unreachable)
                    invalidate()
                }
            }
        }
    }

    private fun bridgeStatus(): BridgeStatus = when {
        state.unreachable -> BridgeStatus.OFFLINE
        state.sessions == null -> BridgeStatus.CHECKING
        else -> BridgeStatus.CONNECTED
    }

    override fun onGetTemplate(): Template =
        buildSessionListTemplate(
            sessions = state.sessions.orEmpty(),
            loading = state.sessions == null,
            error = state.error,
            status = ConnectionStatus.of(bridgeStatus(), vpn.connected),
            creating = state.creating,
            createError = state.createError,
            onCreate = ::create,
            onSelected = { session ->
                if (session.kind == SessionKind.DECISION) {
                    screenManager.push(
                        DecisionScreen(carContext, session, onClosed = ::reload),
                    )
                } else {
                    screenManager.push(ChatScreen(carContext, session))
                }
            },
            context = carContext,
        )
}
