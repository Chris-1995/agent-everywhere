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
import de.hohlbein.agenteverywhere.shared.DecisionState
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DecisionScreen(
    carContext: CarContext,
    private val session: BridgeSession,
    client: BridgeClient = HttpBridgeClient(),
    private val onClosed: () -> Unit = {},
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = DecisionState(client, session.id)
    private var loadInFlight = false
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) {
                load()
                if (state.closed) {
                    close()
                    return@launch
                }
            }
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
        scope.launch {
            load()
            if (state.closed) close() else invalidate()
        }
    }

    private suspend fun load() {
        if (loadInFlight) return
        loadInFlight = true
        state.load()
        loadInFlight = false
    }

    private fun close() {
        onClosed()
        screenManager.pop()
    }

    private fun select(questionId: String, optionId: String) {
        scope.launch {
            state.select(questionId, optionId)
            if (state.closed) close() else invalidate()
        }
    }

    private fun sendAndEnd() {
        scope.launch {
            state.sendAndEnd()
            if (state.closed) close() else invalidate()
        }
    }

    private fun bridgeStatus(): BridgeStatus = when {
        state.unreachable -> BridgeStatus.OFFLINE
        state.loading -> BridgeStatus.CHECKING
        else -> BridgeStatus.CONNECTED
    }

    override fun onGetTemplate(): Template =
        buildDecisionTemplate(
            title = session.title,
            card = state.card,
            loading = state.loading,
            sending = state.sending,
            error = state.error,
            canEnd = state.canEnd,
            onSelect = ::select,
            onSendAndEnd = ::sendAndEnd,
            context = carContext,
            status = ConnectionStatus.of(bridgeStatus(), vpn.connected),
        )
}
