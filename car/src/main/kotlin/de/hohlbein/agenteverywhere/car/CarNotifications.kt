package de.hohlbein.agenteverywhere.car

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import de.hohlbein.agenteverywhere.shared.Message

const val REPLY_RESULT_KEY = "reply_text"
const val EXTRA_SESSION_ID = "session_id"
const val EXTRA_SESSION_TITLE = "session_title"
const val ACTION_REPLY = "de.hohlbein.agenteverywhere.action.REPLY"
const val ACTION_MARK_READ = "de.hohlbein.agenteverywhere.action.MARK_READ"
private const val MESSAGES_CHANNEL_ID = "messages"

fun notificationId(sessionId: String): Int = sessionId.hashCode()

fun replyRemoteInput(): RemoteInput =
    RemoteInput.Builder(REPLY_RESULT_KEY)
        .setLabel("Reply")
        .build()

fun replyAction(context: Context, sessionId: String, title: String): NotificationCompat.Action =
    NotificationCompat.Action.Builder(
        R.drawable.ic_notification,
        "Reply",
        PendingIntent.getService(
            context,
            notificationId(sessionId),
            Intent(context, NotificationReplyService::class.java).apply {
                action = ACTION_REPLY
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_SESSION_TITLE, title)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        ),
    )
        .addRemoteInput(replyRemoteInput())
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .setShowsUserInterface(false)
        .build()

private fun markReadAction(context: Context, sessionId: String): NotificationCompat.Action =
    NotificationCompat.Action.Builder(
        R.drawable.ic_notification,
        "Mark as read",
        PendingIntent.getService(
            context,
            notificationId(sessionId),
            Intent(context, NotificationReplyService::class.java).apply {
                action = ACTION_MARK_READ
                putExtra(EXTRA_SESSION_ID, sessionId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
    )
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
        .setShowsUserInterface(false)
        .build()

private fun ensureChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
        NotificationChannel(
            MESSAGES_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_HIGH,
        ),
    )
}

fun buildAnswerNotification(
    context: Context,
    sessionId: String,
    title: String,
    answer: Message,
): Notification {
    ensureChannel(context)
    val timestamp = if (answer.time > 0) answer.time else System.currentTimeMillis()
    val style = NotificationCompat.MessagingStyle(selfPerson)
        .setConversationTitle(title)
        .addMessage(answer.text, timestamp, agentPerson)
    return NotificationCompat.Builder(context, MESSAGES_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setStyle(style)
        .addAction(replyAction(context, sessionId, title))
        .addAction(markReadAction(context, sessionId))
        .setAutoCancel(true)
        .build()
}

fun postAnswerNotification(context: Context, sessionId: String, title: String, answer: Message) {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return
    manager.notify(notificationId(sessionId), buildAnswerNotification(context, sessionId, title, answer))
}
