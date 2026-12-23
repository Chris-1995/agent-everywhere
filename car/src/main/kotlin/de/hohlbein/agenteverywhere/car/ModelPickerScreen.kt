package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerFlow
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ModelPickerScreen(
    carContext: CarContext,
    private val flow: ModelPickerFlow,
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var query = ""
    private var destroyed = false
    private val changeListener: () -> Unit = { invalidate() }
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            val state = flow.state
            if (shouldReloadOnVpnReconnect(
                    connected,
                    loaded = !state.loading && state.error == null,
                    unreachable = state.unreachable,
                )
            ) {
                flow.load()
            }
            invalidate()
        }
    }

    init {
        flow.addOnChangeListener(changeListener)
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) {
                    destroyed = true
                    vpn.stop()
                    flow.removeOnChangeListener(changeListener)
                    scope.cancel()
                }
            }
        })
        vpn.start()
        scope.launch { flow.load() }
    }

    private fun select(model: ModelInfo, variant: String?) {
        flow.select(model, variant) { switched ->
            if (destroyed) return@select
            if (switched) screenManager.pop() else invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val state = flow.state
        return buildModelPickerTemplate(
            state = state,
            query = query,
            status = ConnectionStatus.of(
                bridgeStatus(
                    checking = state.loading && state.models.isEmpty(),
                    unreachable = state.unreachable,
                ),
                vpn.connected,
            ),
            onQueryChange = {
                query = it
                invalidate()
            },
            onSelect = ::select,
            onRetry = { flow.load() },
        )
    }
}
