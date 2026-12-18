package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatScreen(
    carContext: CarContext,
    private val session: BridgeSession,
    private val client: BridgeClient = HttpBridgeClient(),
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var messages: List<Message>? = null
    private var waiting = false
    private var error: String? = null

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_DESTROY) scope.cancel()
            }
        })
        scope.launch {
            val loaded = runCatching { client.history(session.id, limit = 5) }
            withContext(Dispatchers.Main) {
                loaded.onSuccess {
                    messages = it
                    error = null
                }.onFailure {
                    messages = emptyList()
                    error = it.message ?: "Could not reach the bridge"
                }
                invalidate()
            }
        }
    }

    private fun send(text: String) {
        if (waiting) return
        waiting = true
        error = null
        invalidate()
        scope.launch {
            val result = runCatching { client.say(session.id, text) }
            withContext(Dispatchers.Main) {
                result.onSuccess { reply ->
                    messages = messages.orEmpty() + listOf(
                        reply.user,
                        Message("assistant", reply.answer, System.currentTimeMillis()),
                    )
                }.onFailure {
                    error = it.message ?: "Could not reach the bridge"
                }
                waiting = false
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template =
        buildChatTemplate(
            sessionId = session.id,
            title = session.title,
            messages = messages.orEmpty(),
            loading = messages == null || waiting,
            error = error,
            onReply = ::send,
        )
}
