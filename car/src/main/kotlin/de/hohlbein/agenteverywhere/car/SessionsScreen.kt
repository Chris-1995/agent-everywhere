package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.ChatListEntry
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.refreshFrom
import de.hohlbein.agenteverywhere.shared.toSessions
import de.hohlbein.agenteverywhere.shared.withSession
import de.hohlbein.agenteverywhere.shared.withoutSession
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val FALLBACK_ERROR = "Could not load sessions"
private const val CREATE_ERROR = "Could not create a session"

class SessionsScreen(
    carContext: CarContext,
    private val client: BridgeClient = HttpBridgeClient(
        debugBridgeUrl(carContext) ?: DEFAULT_BRIDGE_URL,
    ),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var state = CarSessionsState()
    @Volatile
    private var pendingReload = false
    @Volatile
    private var listGeneration = 0
    private val listMutex = Mutex()
    private val chatCache by lazy {
        FileChatCacheStore(File(carContext.filesDir, "chat-cache").toPath())
    }
    private val localList by lazy {
        FileChatListStore(File(carContext.filesDir, "local-chats.json").toPath())
    }
    private var entries: List<ChatListEntry>? = null
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch(Dispatchers.Main) {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) reload()
            invalidate()
        }
    }

    init {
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
                val startGeneration = listGeneration
                val result = runCatching {
                    client.sessionsWithMessages(limit = 10, historyLimit = 5)
                }
                // A create or remove that lands during the fetch bumps the generation;
                // this response is stale and the list is fetched again.
                val refresh = listMutex.withLock {
                    if (pendingReload || startGeneration != listGeneration) {
                        null
                    } else {
                        val current = entries ?: runCatching { localList.load() }
                            .getOrDefault(emptyList())
                        val refreshed = result.getOrNull()?.refreshFrom(current) ?: current
                        if (result.isSuccess) {
                            entries = refreshed
                            runCatching { localList.save(refreshed) }
                        }
                        refreshed
                    }
                }
                val reloadAgain = withContext(Dispatchers.Main) {
                    if (refresh == null || pendingReload || startGeneration != listGeneration) {
                        pendingReload = false
                        state = state.loadStarted()
                        true
                    } else {
                        result.onSuccess { sessions ->
                            state = state.loaded(refresh.toSessions(serverSessions = sessions))
                            invalidate()
                        }.onFailure {
                            val unreachable = it.isBridgeUnreachable()
                            state = state.loadFailed(
                                it.message ?: FALLBACK_ERROR,
                                unreachable,
                                refresh.toSessions(),
                            )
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
            val result = runCatching {
                val id = createCarSession(client)
                val session = BridgeSession(id = id, title = "")
                listMutex.withLock {
                    val current = entries ?: runCatching { localList.load() }
                        .getOrDefault(emptyList())
                    val next = current.withSession(session)
                    entries = next
                    listGeneration++
                    runCatching { localList.save(next) }
                }
                session
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { session ->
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
        state = state.deleted(target.id)
        invalidate()
        scope.launch {
            withContext(Dispatchers.IO) {
                listMutex.withLock {
                    val current = entries ?: runCatching { localList.load() }
                        .getOrDefault(emptyList())
                    val next = current.withoutSession(target.id)
                    entries = next
                    listGeneration++
                    runCatching { localList.save(next) }
                }
                runCatching { chatCache.remove(target.id) }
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
