package de.hohlbein.agenteverywhere.car

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.AddExistingFlow
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.ServerSessionsApi
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.debugCarSearchQuery
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Add Existing for the car: loads server sessions through the shared AddExistingFlow and
 * hands the picked session back to the session list, which adds it to the local list and
 * opens it.
 */
class AddExistingScreen(
    carContext: CarContext,
    client: ServerSessionsApi,
    private val onSelected: (BridgeSession) -> Unit = {},
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var query = ""
    private var destroyed = false
    private val flow = AddExistingFlow(
        client = client,
        scope = scope,
        onState = { if (!destroyed) invalidate() },
    )
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            val state = flow.state
            if (shouldReloadOnVpnReconnect(
                    connected,
                    loaded = state.loading || (state.loaded && state.error == null),
                    unreachable = state.unreachable,
                )
            ) {
                flow.load()
            }
            invalidate()
        }
    }

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) {
                    destroyed = true
                    vpn.stop()
                    scope.cancel()
                }
            }
        })
        vpn.start()
        query = debugCarSearchQuery(carContext).orEmpty()
        if (query.isNotBlank()) flow.setQuery(query)
        Log.d(CAR_E2E_LOG_TAG, "addExistingScreen")
        flow.load()
    }

    override fun onGetTemplate(): Template {
        val state = flow.state
        val first = state.visibleSessions.firstOrNull()
        val firstDetail = first?.let {
            "${it.id}|${it.title}|${it.kind.wire}|${it.updated}"
        } ?: "-"
        Log.d(
            CAR_E2E_LOG_TAG,
            "addExistingPicker loading=${state.loading} visible=${state.visibleSessions.size} " +
                "query=${query.ifEmpty { "-" }} hasMore=${state.hasMore} first=$firstDetail",
        )
        return buildAddExistingTemplate(
            state = state,
            query = query,
            status = ConnectionStatus.of(
                bridgeStatus(
                    checking = state.loading && state.sessions.isEmpty(),
                    unreachable = state.unreachable,
                ),
                vpn.connected,
            ),
            onQueryChange = {
                query = it
                flow.setQuery(it)
            },
            onSelect = { session ->
                if (!destroyed) onSelected(session)
            },
            onRetry = { flow.retry() },
        )
    }
}
