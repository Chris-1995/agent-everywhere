package de.hohlbein.agenteverywhere.car

import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.debugBridgeUrl
import de.hohlbein.agenteverywhere.shared.isBridgeUnreachable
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
import kotlinx.coroutines.withContext

private const val FALLBACK_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"
private const val DELETE_ERROR = "Could not delete the session"

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(
        debugBridgeUrl(carContext) ?: DEFAULT_BRIDGE_URL,
    ),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var state = CarSessionsState()
    private var pendingReload = false
    private val chatCache by lazy {
        FileChatCacheStore(File(carContext.filesDir, "chat-cache").toPath())
    }
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch(Dispatchers.Main) {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) reload()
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
                    if (state.pendingDelete != null) {
                        cancelDelete()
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
        if (state.loading) {
            pendingReload = true
            return
        }
        if (state.creating || state.deleting) return
        state = state.loadStarted()
        scope.launch {
            while (true) {
                val result = runCatching {
                    client.sessionsWithMessages(limit = 10, historyLimit = 5)
                }
                val reloadAgain = withContext(Dispatchers.Main) {
                    // A reload queued during this fetch (for example after a delete) makes
                    // this response stale, so discard it and fetch the list again.
                    if (pendingReload) {
                        pendingReload = false
                        state = state.loadStarted()
                        true
                    } else {
                        result.onSuccess { sessions ->
                            val next = state.loaded(sessions)
                            state = next
                            if (next.createDirectly) create() else invalidate()
                        }.onFailure {
                            val unreachable = it.isBridgeUnreachable()
                            state = state.loadFailed(it.message ?: FALLBACK_ERROR, unreachable)
                            invalidate()
                        }
                        false
                    }
                }
                if (!reloadAgain) break
            }
        }
    }

    private fun create() {
        if (state.creating) return
        state = state.startCreate()
        invalidate()
        scope.launch {
            val result = runCatching { createCarSession(client) }
            withContext(Dispatchers.Main) {
                result.onSuccess { id ->
                    val session = BridgeSession(id = id, title = "")
                    state = state.created(session)
                    invalidate()
                    screenManager.push(ChatScreen(carContext, session))
                }.onFailure {
                    val unreachable = it.isBridgeUnreachable()
                    state = state.createFailed(it.message ?: CREATE_ERROR, unreachable)
                    invalidate()
                }
            }
        }
    }

    private fun requestDelete(session: BridgeSession) {
        if (state.deleting) return
        state = state.requestDelete(session)
        invalidate()
    }

    private fun cancelDelete() {
        if (state.deleting) return
        state = state.cancelDelete()
        invalidate()
    }

    private fun confirmDelete() {
        val target = state.pendingDelete ?: return
        if (state.deleting) return
        state = state.startDelete()
        invalidate()
        scope.launch {
            val result = runCatching {
                client.deleteSession(target.id).also { deleted ->
                    if (deleted) runCatching { chatCache.remove(target.id) }
                }
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    state = state.deleted(target.id)
                    reload()
                    invalidate()
                }.onFailure {
                    val unreachable = it.isBridgeUnreachable()
                    state = state.deleteFailed(it.message ?: DELETE_ERROR, unreachable)
                    invalidate()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val status = ConnectionStatus.of(
            bridgeStatus(
                checking = state.sessions == null || state.deleting,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )
        val pending = state.pendingDelete
        if (pending != null) {
            return buildDeleteConfirmationTemplate(
                session = pending,
                deleting = state.deleting,
                error = state.deleteError,
                status = status,
                onConfirm = ::confirmDelete,
                onCancel = ::cancelDelete,
                context = carContext,
            )
        }
        return buildSessionListTemplate(
            sessions = state.sessions.orEmpty(),
            loading = state.sessions == null,
            error = state.error,
            onRetry = ::reload,
            status = status,
            creating = state.creating,
            createError = state.createError,
            onCreate = ::create,
            onSelected = { session ->
                if (session.kind == SessionKind.DECISION) {
                    screenManager.push(
                        DecisionScreen(carContext, session, onClosed = ::reload),
                    )
                } else {
                    screenManager.push(ChatScreen(carContext, session))
                }
            },
            onDelete = ::requestDelete,
            context = carContext,
        )
    }
}
