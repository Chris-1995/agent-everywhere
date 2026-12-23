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
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.markdownToPlainText
import java.security.MessageDigest

const val REPLY_RESULT_KEY = "reply_text"
const val EXTRA_SESSION_ID = "session_id"
const val EXTRA_SESSION_TITLE = "session_title"
const val EXTRA_SESSION_KIND = "session_kind"
const val ACTION_REPLY = "de.hohlbein.agenteverywhere.action.REPLY"
const val ACTION_MARK_READ = "de.hohlbein.agenteverywhere.action.MARK_READ"
private const val MESSAGES_CHANNEL_ID = "messages"
private const val ANSWER_LOG_PREFS = "answer-notifications"
private const val ANSWER_LOG_KEY = "keys"
private const val ANSWER_LOG_MAX = 64
private val answerLogLock = Any()
private val answerLogFallback = LinkedHashSet<String>()

fun notificationId(sessionId: String): Int = sessionId.hashCode()

private fun answerNotificationKey(sessionId: String, answer: Message): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(
        "$sessionId\n${answer.role}\n${answer.time}\n${answer.text}".toByteArray(Charsets.UTF_8),
    )
    return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Returns false when this exact answer was already posted on this device. */
private fun rememberAnswerNotification(context: Context, key: String): Boolean {
    return synchronized(answerLogLock) {
        val prefs = runCatching {
            val app = context.applicationContext ?: context
            app.getSharedPreferences(ANSWER_LOG_PREFS, Context.MODE_PRIVATE)
        }.getOrNull()
        if (prefs == null) {
            if (key in answerLogFallback) {
                false
            } else {
                answerLogFallback.add(key)
                while (answerLogFallback.size > ANSWER_LOG_MAX) {
                    answerLogFallback.remove(answerLogFallback.first())
                }
                true
            }
        } else {
            val keys = (prefs.getString(ANSWER_LOG_KEY, "") ?: "")
                .split('\n')
                .filter { it.isNotEmpty() }
                .toMutableList()
            if (key in keys) {
                false
            } else {
                keys.add(key)
                while (keys.size > ANSWER_LOG_MAX) keys.removeAt(0)
                prefs.edit().putString(ANSWER_LOG_KEY, keys.joinToString("\n")).apply()
                true
            }
        }
    }
}

fun replyRemoteInput(): RemoteInput =
    RemoteInput.Builder(REPLY_RESULT_KEY)
        .setLabel("Reply")
        .build()

fun replyAction(
    context: Context,
    sessionId: String,
    title: String,
    kind: SessionKind? = null,
): NotificationCompat.Action =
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
                kind?.let { putExtra(EXTRA_SESSION_KIND, it.wire) }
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

fun ensureMessageChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
        NotificationChannel(
            MESSAGES_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_HIGH,
        ),
    )
}

private fun openSessionIntent(
    context: Context,
    sessionId: String,
    title: String,
    kind: SessionKind,
): Intent? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
        addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        putExtra(EXTRA_SESSION_ID, sessionId)
        putExtra(EXTRA_SESSION_TITLE, title)
        putExtra(EXTRA_SESSION_KIND, kind.wire)
    }

private fun openSessionPendingIntent(
    context: Context,
    sessionId: String,
    title: String,
    kind: SessionKind,
): PendingIntent? =
    openSessionIntent(context, sessionId, title, kind)?.let { intent ->
        PendingIntent.getActivity(
            context,
            notificationId(sessionId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

fun buildAnswerNotification(
    context: Context,
    sessionId: String,
    title: String,
    answer: Message,
    kind: SessionKind? = null,
): Notification {
    ensureMessageChannel(context)
    val timestamp = if (answer.time > 0) answer.time else System.currentTimeMillis()
    val style = NotificationCompat.MessagingStyle(selfPerson)
        .setConversationTitle(title)
        .addMessage(markdownToPlainText(answer.text), timestamp, agentPerson)
    val builder = NotificationCompat.Builder(context, MESSAGES_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setStyle(style)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .addAction(replyAction(context, sessionId, title, kind))
        .addAction(markReadAction(context, sessionId))
        .setAutoCancel(true)
    if (kind != null) {
        openSessionPendingIntent(context, sessionId, title, kind)?.let { builder.setContentIntent(it) }
    }
    return builder.build()
}

fun postAnswerNotification(
    context: Context,
    sessionId: String,
    title: String,
    answer: Message,
    kind: SessionKind? = null,
) {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return
    if (!rememberAnswerNotification(context, answerNotificationKey(sessionId, answer))) return
    manager.notify(
        notificationId(sessionId),
        buildAnswerNotification(context, sessionId, title, answer, kind),
    )
}

fun buildReplyFailureNotification(
    context: Context,
    sessionId: String,
    title: String,
    error: String,
    replyText: String,
    kind: SessionKind? = null,
): Notification {
    ensureMessageChannel(context)
    val timestamp = System.currentTimeMillis()
    val style = NotificationCompat.MessagingStyle(selfPerson)
        .setConversationTitle(title)
    if (replyText.isNotBlank()) {
        style.addMessage(replyText, timestamp, selfPerson)
    }
    style.addMessage("Not sent: $error", timestamp, agentPerson)
    val builder = NotificationCompat.Builder(context, MESSAGES_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setStyle(style)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .addAction(replyAction(context, sessionId, title, kind))
        .addAction(markReadAction(context, sessionId))
        .setAutoCancel(true)
    if (kind != null) {
        openSessionPendingIntent(context, sessionId, title, kind)?.let { builder.setContentIntent(it) }
    }
    return builder.build()
}

fun postReplyFailureNotification(
    context: Context,
    sessionId: String,
    title: String,
    error: String,
    replyText: String,
    kind: SessionKind? = null,
) {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return
    manager.notify(
        notificationId(sessionId),
        buildReplyFailureNotification(context, sessionId, title, error, replyText, kind),
    )
}
