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

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessions: List<BridgeSession>? = null
    private var loaded = false
    private var unreachable = false
    private var error: String? = null
    private var loading = false
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch(Dispatchers.Main) {
            if (shouldReloadOnVpnReconnect(connected, loaded, unreachable)) reload()
            invalidate()
        }
    }

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) {
                    vpn.stop()
                    scope.cancel()
                }
            }
        })
        vpn.start()
        reload()
    }

    private fun reload() {
        if (loading) return
        loading = true
        scope.launch {
            val result = runCatching {
                client.sessionsWithMessages(limit = 10, historyLimit = 5)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    sessions = it
                    loaded = true
                    unreachable = false
                    error = null
                }.onFailure {
                    sessions = emptyList()
                    loaded = false
                    unreachable = it.isBridgeUnreachable()
                    // Unreachable is shown by the bridge status row, not an error row.
                    error = if (unreachable) null else it.message ?: FALLBACK_ERROR
                }
                loading = false
                invalidate()
            }
        }
    }

    private fun bridgeStatus(): BridgeStatus = when {
        sessions == null -> BridgeStatus.CHECKING
        unreachable -> BridgeStatus.OFFLINE
        else -> BridgeStatus.CONNECTED
    }

    override fun onGetTemplate(): Template {
        val loaded = sessions
        return buildSessionListTemplate(
            sessions = loaded.orEmpty(),
            loading = loaded == null,
            error = error,
            status = ConnectionStatus.of(bridgeStatus(), vpn.connected),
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
}
