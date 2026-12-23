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
    private var skipped = 0
    private val contentLimit by lazy {
        val hostLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(HISTORY_FALLBACK_ROW_LIMIT)
        historyRowLimit(hostLimit)
    }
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

    private fun visibleCount(): Int = state.messages.orEmpty().count { it.text.isNotBlank() }

    private fun loadOlder() {
        if (state.loadingOlder || state.messages == null) return
        val slots = messageSlots()
        val canAdvanceLoaded =
            historySkippedAfterLoadOlder(visibleCount(), skipped, slots) != skipped
        if (!state.hasMoreOlder && !canAdvanceLoaded) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (state.hasMoreOlder) state.loadOlder()
            skipped = historySkippedAfterLoadOlder(visibleCount(), skipped, messageSlots())
            invalidate()
        }
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val status = currentStatus()
        return buildChatHistoryTemplate(
            title = session.title,
            messages = state.messages.orEmpty(),
            loading = state.messages == null || state.reloading,
            loadingOlder = state.loadingOlder,
            hasMoreOlder = state.hasMoreOlder,
            error = state.error,
            onLoadOlder = ::loadOlder,
            kind = session.kind,
            status = status,
            context = carContext,
            listLimit = contentLimit,
            skipped = skipped,
        )
    }
}
