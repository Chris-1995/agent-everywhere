package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

/** Local session search opened from the truncated-list row of the car session list. */
class LocalSessionsScreen(
    carContext: CarContext,
    private val sessions: List<BridgeSession>,
    private val status: ConnectionStatus = ConnectionStatus(),
    private val onSelected: (BridgeSession) -> Unit = {},
) : Screen(carContext) {
    private var query = ""
    private var destroyed = false

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) destroyed = true
            }
        })
    }

    override fun onGetTemplate(): Template = buildLocalSessionsTemplate(
        sessions = sessions,
        query = query,
        status = status,
        onQueryChange = {
            query = it
            invalidate()
        },
        onSelect = { session ->
            if (!destroyed) onSelected(session)
        },
    )
}
