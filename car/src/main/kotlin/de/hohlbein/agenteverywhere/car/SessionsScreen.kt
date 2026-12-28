package de.hohlbein.agenteverywhere.car

import android.util.Log
import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.SessionsFlow
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.debugBridgeUrl
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.SessionKind
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(
        debugBridgeUrl(carContext) ?: DEFAULT_BRIDGE_URL,
    ),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var state = PhoneSessionsState()
    private var page = 0
    private val contentLimit by lazy {
        val hostLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(SESSION_LIST_MAX_ITEMS)
        Log.d(CAR_E2E_LOG_TAG, "getContentLimit=$hostLimit")
        sessionListRowLimit(hostLimit)
    }
    private val chatCache by lazy {
        FileChatCacheStore(File(carContext.filesDir, "chat-cache").toPath())
    }
    private val localList by lazy {
        FileChatListStore(File(carContext.filesDir, "local-chats.json").toPath())
    }
    private val flow = SessionsFlow(
        client = client,
        channel = CAR_CHANNEL,
        device = CAR_DEVICE,
        scope = scope,
        onState = {
            state = it
            invalidate()
        },
        onOpen = ::showSession,
        cache = chatCache,
        localList = localList,
        agent = CAR_AGENT,
    )
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) {
                reload()
            }
            invalidate()
        }
    }

    init {
        // At the root of the stack the default back behavior (ScreenManager.pop) does
        // nothing, so BACK leaves the car app instead. A pending delete takes back first.
        carContext.onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (state.pendingDeleteId != null) {
                        flow.cancelDelete()
                    } else {
                        carContext.finishCarApp()
                    }
                }
            },
        )
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> reload()
                    Lifecycle.Event.ON_DESTROY -> {
                        vpn.stop()
                        scope.cancel()
                    }
                    else -> Unit
                }
            }
        })
        vpn.start()
        reload()
    }

    private fun reload() {
        page = 0
        flow.load()
    }

    private fun showSession(session: BridgeSession) {
        Log.d(CAR_E2E_LOG_TAG, "openSession=${session.id} kind=${session.kind.wire}")
        if (session.kind == SessionKind.DECISION) {
            screenManager.push(
                DecisionScreen(carContext, session, client, onClosed = ::reload),
            )
        } else {
            screenManager.push(ChatScreen(carContext, session, client))
        }
    }

    private fun openAddExisting() {
        screenManager.push(
            AddExistingScreen(
                carContext = carContext,
                client = client,
                onSelected = ::addExisting,
            ),
        )
    }

    private fun addExisting(session: BridgeSession) {
        Log.d(CAR_E2E_LOG_TAG, "addExistingPicked=${session.id}")
        // The picker closes so back from the opened session returns to the session list.
        screenManager.pop()
        flow.addExisting(session)
    }

    private fun openLocalSessions() {
        screenManager.push(
            LocalSessionsScreen(
                carContext = carContext,
                sessions = state.sessions.orEmpty(),
                status = currentStatus(),
                onSelected = ::openLocalSession,
            ),
        )
    }

    private fun openLocalSession(session: BridgeSession) {
        screenManager.pop()
        flow.open(session)
    }

    private fun requestDelete(session: BridgeSession) {
        Log.d(CAR_E2E_LOG_TAG, "deleteConfirm=${session.id}")
        flow.requestDelete(session.id)
    }

    private fun nextPage() {
        val next = (page + 1).coerceAtMost(SESSION_LIST_MAX_PAGES - 1)
        if (next == page) return
        page = next
        invalidate()
    }

    private fun currentStatus(): ConnectionStatus =
        ConnectionStatus.of(
            bridgeStatus(
                checking = state.sessions == null,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )

    override fun onGetTemplate(): Template {
        Log.d(CAR_E2E_LOG_TAG, "sessionsPage=${page + 1}")
        val status = currentStatus()
        val pending = CarSessionsState.of(state).pendingDelete
        if (pending != null) {
            return buildDeleteConfirmationTemplate(
                session = pending,
                status = status,
                onConfirm = flow::confirmDelete,
                onCancel = flow::cancelDelete,
                context = carContext,
            )
        }
        return buildSessionListTemplate(
            sessions = state.sessions.orEmpty(),
            loading = state.sessions == null,
            error = state.loadError,
            onRetry = ::reload,
            status = status,
            creating = state.creating,
            createError = state.createError,
            onCreate = flow::create,
            onAddExisting = ::openAddExisting,
            onSelected = flow::open,
            onDelete = ::requestDelete,
            page = page,
            listLimit = contentLimit,
            onMore = ::nextPage,
            onSearchLocal = ::openLocalSessions,
            context = carContext,
            notificationsEnabled = notificationsAllowed(carContext),
        )
    }
}
