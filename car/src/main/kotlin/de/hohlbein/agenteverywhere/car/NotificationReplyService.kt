package de.hohlbein.agenteverywhere.car

import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import de.hohlbein.agenteverywhere.shared.AnswerWatcher
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.sendReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NotificationReplyService : Service() {
    companion object {
        // MainActivity points this at the debug fake bridge; release keeps the default.
        @Volatile
        var bridgeUrl: String = DEFAULT_BRIDGE_URL
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val client: BridgeClient by lazy { HttpBridgeClient(bridgeUrl) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MARK_READ -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val fingerprint = intent.getStringExtra(EXTRA_ANSWER_FINGERPRINT)
                if (sessionId != null) {
                    NotificationManagerCompat.from(this).cancel(notificationId(sessionId))
                }
                if (sessionId != null && fingerprint != null) {
                    // Handled, not only cancelled: the answer watch must not post it again.
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            AnswerWatcher(answerWatchStore(this@NotificationReplyService))
                                .markHandled(sessionId, fingerprint)
                        }
                        stopSelf(startId)
                    }
                } else {
                    stopSelf(startId)
                }
            }
            ACTION_REPLY -> receiveReply(intent, startId)
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun receiveReply(intent: Intent, startId: Int) {
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
        val title = intent.getStringExtra(EXTRA_SESSION_TITLE).orEmpty()
        val kind = intent.getStringExtra(EXTRA_SESSION_KIND)
            ?.takeIf { it.isNotBlank() }
            ?.let { SessionKind.fromWire(it) }
        val results = RemoteInput.getResultsFromIntent(intent)
        val text = results?.getCharSequence(REPLY_RESULT_KEY)
        scope.launch {
            try {
                receiveNotificationReply(
                    sessionId = sessionId,
                    text = text,
                    send = { id, replyText ->
                        withContext(Dispatchers.IO) { sendReply(client, id, replyText) }
                    },
                    onReply = { id, reply ->
                        postAnswerNotification(
                            this@NotificationReplyService,
                            id,
                            title,
                            Message("assistant", reply.answer, reply.time),
                            kind,
                        )
                    },
                    onFailure = { replyText, error ->
                        postReplyFailureNotification(
                            this@NotificationReplyService,
                            sessionId.orEmpty(),
                            title,
                            error,
                            replyText,
                            kind,
                        )
                    },
                )
            } finally {
                stopSelf(startId)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
