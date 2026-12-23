package de.hohlbein.agenteverywhere

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.car.VisibleChat
import de.hohlbein.agenteverywhere.car.cancelAnswerNotification

private fun Context.findLifecycleOwner(): LifecycleOwner? {
    var context: Context? = this
    while (context != null) {
        if (context is LifecycleOwner) return context
        context = (context as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * Marks the shown session read and keeps it out of the notification shade while it is
 * resumed; a chat that goes to the background gets answer notifications again.
 */
@Composable
fun SessionPresence(sessionId: String) {
    val context = LocalContext.current
    val lifecycle = context.findLifecycleOwner()?.lifecycle
    DisposableEffect(lifecycle, sessionId) {
        fun show() {
            VisibleChat.opened(sessionId)
            cancelAnswerNotification(context, sessionId)
        }
        val observer = lifecycle?.let { owner ->
            val eventObserver = object : LifecycleEventObserver {
                override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> show()
                        Lifecycle.Event.ON_PAUSE -> VisibleChat.closed(sessionId)
                        else -> Unit
                    }
                }
            }
            owner.addObserver(eventObserver)
            eventObserver
        }
        // The activity is usually already resumed when the screen first composes.
        if (lifecycle == null || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            show()
        }
        onDispose {
            observer?.let { lifecycle?.removeObserver(it) }
            VisibleChat.closed(sessionId)
        }
    }
}
