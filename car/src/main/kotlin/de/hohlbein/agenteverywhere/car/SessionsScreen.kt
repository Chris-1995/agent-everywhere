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
import de.hohlbein.agenteverywhere.shared.SessionKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessions: List<BridgeSession>? = null
    private var error: String? = null

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) scope.cancel()
            }
        })
        reload()
    }

    private fun reload() {
        scope.launch {
            val loaded = runCatching {
                client.sessionsWithMessages(limit = 10, historyLimit = 5)
            }
            withContext(Dispatchers.Main) {
                loaded.onSuccess {
                    sessions = it
                    error = null
                }.onFailure {
                    sessions = emptyList()
                    error = "Could not reach the bridge"
                }
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val loaded = sessions
        return buildSessionListTemplate(
            sessions = loaded.orEmpty(),
            loading = loaded == null,
            error = error,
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
