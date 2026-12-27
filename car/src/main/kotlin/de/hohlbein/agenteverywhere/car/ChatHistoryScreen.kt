package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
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
    private val paging = HistoryPaging()
    private val onStateChanged: () -> Unit = { invalidate() }
    private val contentLimit by lazy {
        val hostLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(HISTORY_FALLBACK_ROW_LIMIT)
        historyRowLimit(hostLimit)
    }
    private val vpn = VpnWatcher(carContext) { invalidate() }

    init {
        state.addOnChangeListener(onStateChanged)
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) {
                    state.removeOnChangeListener(onStateChanged)
                    vpn.stop()
                    scope.cancel()
                }
            }
        })
        vpn.start()
    }

    private fun currentStatus(): ConnectionStatus =
        ConnectionStatus.of(
            bridgeStatus(
                checking = state.messages == null || state.reloading,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )

    private fun messageSlots(): Int =
        historyMessageSlots(contentLimit, statusRows(currentStatus()).size)

    private fun loadOlder() {
        if (state.loadingOlder || state.messages == null) return
        val messages = state.messages.orEmpty()
        val step = paging.nextOlderStep(messages, messageSlots()) ?: return
        if (!step.hasOlderLoaded && !state.hasMoreOlder) return
        if (step.hasOlderLoaded) {
            if (paging.advanceTo(messages, step.boundary)) invalidate()
            return
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val loaded = state.loadOlder()
            if (loaded) paging.advanceTo(state.messages.orEmpty(), step.boundary)
            invalidate()
        }
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val status = currentStatus()
        val messages = state.messages.orEmpty()
        val loading = state.messages == null || state.reloading
        if (!loading) {
            paging.window(messages, historyMessageSlots(contentLimit, statusRows(status).size))
        }
        return buildChatHistoryTemplate(
            title = session.title,
            messages = chatMessages(state, includePartial = false),
            loading = loading,
            loadingOlder = state.loadingOlder,
            hasMoreOlder = state.hasMoreOlder,
            error = state.error,
            onLoadOlder = ::loadOlder,
            kind = session.kind,
            status = status,
            context = carContext,
            listLimit = contentLimit,
            olderThan = paging.olderThan,
        )
    }
}
