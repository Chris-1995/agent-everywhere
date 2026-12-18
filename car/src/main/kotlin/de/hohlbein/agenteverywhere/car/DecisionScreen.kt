package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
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

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) scope.cancel()
            }
        })
        scope.launch {
            state.load()
            if (state.closed) close() else invalidate()
        }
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
        )
}
