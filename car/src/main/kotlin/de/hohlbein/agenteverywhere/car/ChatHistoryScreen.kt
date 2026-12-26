package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.ChatState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.chatMessages
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Separate screen so the host back action returns to the chat instead of the session list. */
class ChatHistoryScreen(
    carContext: CarContext,
    private val session: BridgeSession,
    private val state: ChatState,
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var windowStart = 0
    private val vpn = VpnWatcher(carContext) { invalidate() }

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
    }

    private fun loadOlder() {
        if (state.loadingOlder || !state.hasMoreOlder) return
        windowStart = 0
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            state.loadOlder()
            invalidate()
        }
        invalidate()
    }

    private fun showNewer() {
        windowStart += HISTORY_WINDOW_STEP
        invalidate()
    }

    private fun showEarlier() {
        windowStart = (windowStart - HISTORY_WINDOW_STEP).coerceAtLeast(0)
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val status = ConnectionStatus.of(
            bridgeStatus(
                checking = state.messages == null || state.reloading,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )
        return buildChatHistoryTemplate(
            title = session.title,
            messages = chatMessages(state, includePartial = false),
            loading = state.messages == null || state.reloading,
            loadingOlder = state.loadingOlder,
            hasMoreOlder = state.hasMoreOlder,
            error = state.error,
            onLoadOlder = ::loadOlder,
            onBack = { screenManager.pop() },
            kind = session.kind,
            status = status,
            context = carContext,
            windowStart = windowStart,
            onNewer = ::showNewer,
            onOlderWindow = ::showEarlier,
        )
    }
}
