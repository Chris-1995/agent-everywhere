package de.hohlbein.agenteverywhere.car

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.answerFingerprint
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.markdownToPlainText

const val REPLY_RESULT_KEY = "reply_text"
const val EXTRA_SESSION_ID = "session_id"
const val EXTRA_SESSION_TITLE = "session_title"
const val EXTRA_SESSION_KIND = "session_kind"
const val EXTRA_ANSWER_FINGERPRINT = "answer_fingerprint"
const val ACTION_REPLY = "de.hohlbein.agenteverywhere.action.REPLY"
const val ACTION_MARK_READ = "de.hohlbein.agenteverywhere.action.MARK_READ"
internal const val TAG = "AgentEverywhere"
internal const val MESSAGES_CHANNEL_ID = "messages"

// Answers that arrive while their chat is on screen stay on this low channel: no heads-up,
// no sound, only the shade entry.
internal const val OPEN_CHAT_CHANNEL_ID = "messages_open"

private const val ANSWER_LOG_PREFS = "answer-notifications"
private const val ANSWER_LOG_KEY = "keys"
private val answerLogLock = Any()
private val answerLogFallback = AnswerLedger(object : AnswerLedgerStore {
    private var keys: String? = null

    override fun read(): String? = keys

    override fun write(keys: String) {
        this.keys = keys
    }
})

fun notificationId(sessionId: String): Int = sessionId.hashCode()

private fun prefsAnswerLedger(context: Context): AnswerLedger? {
    val prefs = runCatching {
        val app = context.applicationContext ?: context
        app.getSharedPreferences(ANSWER_LOG_PREFS, Context.MODE_PRIVATE)
    }.getOrNull() ?: return null
    return AnswerLedger(object : AnswerLedgerStore {
        override fun read(): String? = prefs.getString(ANSWER_LOG_KEY, "")

        override fun write(keys: String) {
            prefs.edit().putString(ANSWER_LOG_KEY, keys).apply()
        }
    })
}

/** Returns false when this exact answer was already posted on this device. */
private fun rememberAnswerNotification(context: Context, key: String): Boolean =
    synchronized(answerLogLock) {
        (prefsAnswerLedger(context) ?: answerLogFallback).remember(key)
    }

private fun answerLedgerKey(
    sessionId: String,
    messages: List<Message>,
    fingerprint: String?,
): String? {
    val answer = messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
    return when {
        answer != null -> answerNotificationKey(sessionId, answer)
        fingerprint != null -> "$sessionId\n$fingerprint"
        else -> null
    }
}

/** One line of a messaging card: plain text, already markdown-free. */
data class AnswerLine(val text: String, val time: Long, val fromUser: Boolean)

/**
 * The conversation a messaging card shows, oldest first, with the agent's text as plain
 * text. Pure so the JVM tests can check the content without an Android notification.
 */
fun answerLines(messages: List<Message>): List<AnswerLine> =
    messages.filter { it.text.isNotBlank() }.map { message ->
        AnswerLine(
            text = if (message.role == "user") message.text else markdownToPlainText(message.text),
            time = message.time,
            fromUser = message.role == "user",
        )
    }

fun cancelAnswerNotification(context: Context, sessionId: String) {
    NotificationManagerCompat.from(context).cancel(notificationId(sessionId))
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

private fun markReadAction(
    context: Context,
    sessionId: String,
    fingerprint: String?,
): NotificationCompat.Action =
    NotificationCompat.Action.Builder(
        R.drawable.ic_notification,
        "Mark as read",
        PendingIntent.getService(
            context,
            notificationId(sessionId),
            Intent(context, NotificationReplyService::class.java).apply {
                action = ACTION_MARK_READ
                putExtra(EXTRA_SESSION_ID, sessionId)
                fingerprint?.let { putExtra(EXTRA_ANSWER_FINGERPRINT, it) }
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
    manager.createNotificationChannel(
        NotificationChannel(
            OPEN_CHAT_CHANNEL_ID,
            "Messages while a chat is open",
            NotificationManager.IMPORTANCE_LOW,
        ),
    )
}

/** The normal high channel, or the quiet one while the chat is on screen. */
fun messageChannelId(quiet: Boolean): String =
    if (quiet) OPEN_CHAT_CHANNEL_ID else MESSAGES_CHANNEL_ID

/**
 * Whether a card can actually appear: the app is allowed to notify and the channel
 * it would use is not turned off. A blocked channel accepts `notify()` and shows
 * nothing, so it counts as disabled.
 */
fun notificationsAllowed(context: Context, quiet: Boolean = false): Boolean {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return false
    val channel = context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(messageChannelId(quiet))
        ?: return true
    return channel.importance != NotificationManager.IMPORTANCE_NONE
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
    messages: List<Message>,
    kind: SessionKind? = null,
    onlyAlertOnce: Boolean = false,
    quiet: Boolean = false,
    fingerprint: String? = null,
): Notification {
    ensureMessageChannel(context)
    val style = NotificationCompat.MessagingStyle(selfPerson)
        .setConversationTitle(title)
    answerLines(messages).forEach { line ->
        style.addMessage(
            line.text,
            if (line.time > 0) line.time else System.currentTimeMillis(),
            if (line.fromUser) selfPerson else agentPerson,
        )
    }
    val builder = NotificationCompat.Builder(context, messageChannelId(quiet))
        .setSmallIcon(R.drawable.ic_notification)
        .setStyle(style)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        // Show the answer text on the lock screen instead of "contents hidden".
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .addAction(replyAction(context, sessionId, title, kind))
        .addAction(markReadAction(context, sessionId, fingerprint))
        .setAutoCancel(true)
        .setOnlyAlertOnce(onlyAlertOnce)
    if (kind != null) {
        openSessionPendingIntent(context, sessionId, title, kind)?.let { builder.setContentIntent(it) }
    }
    return builder.build()
}

fun postAnswerNotification(
    context: Context,
    sessionId: String,
    title: String,
    messages: List<Message>,
    kind: SessionKind? = null,
    onlyAlertOnce: Boolean = false,
    quiet: Boolean = false,
    fingerprint: String? = null,
): Boolean {
    // A card for an answer the user is already looking at would only repeat it; the
    // quiet channel is the exception, used by the background watch while a chat stays open.
    if (VisibleChat.isOpen(sessionId) && !quiet) return false

    val manager = NotificationManagerCompat.from(context)
    if (!notificationsAllowed(context, quiet)) {
        // The car session list shows a hint for this; never drop a post without a trace.
        Log.w(TAG, "Answer notification for $sessionId not shown: notifications or the channel are disabled")
        return false
    }
    val ledgerKey = answerLedgerKey(sessionId, messages, fingerprint)
    if (ledgerKey != null && !rememberAnswerNotification(context, ledgerKey)) {
        // The card already exists; callers may record the answer as delivered.
        Log.i(TAG, "Answer notification for $sessionId already posted")
        return true
    }
    return runCatching {
        manager.notify(
            notificationId(sessionId),
            buildAnswerNotification(
                context,
                sessionId,
                title,
                messages,
                kind,
                onlyAlertOnce,
                quiet,
                fingerprint,
            ),
        )
    }.onFailure {
        Log.w(TAG, "Answer notification for $sessionId failed", it)
    }.isSuccess
}

fun postAnswerNotification(
    context: Context,
    sessionId: String,
    title: String,
    answer: Message,
    kind: SessionKind? = null,
    onlyAlertOnce: Boolean = false,
    quiet: Boolean = false,
    fingerprint: String? = null,
): Boolean =
    postAnswerNotification(
        context,
        sessionId,
        title,
        listOf(answer),
        kind,
        onlyAlertOnce,
        quiet,
        fingerprint ?: answerFingerprint(answer),
    )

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
        .addAction(markReadAction(context, sessionId, null))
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
    if (!manager.areNotificationsEnabled()) {
        Log.w(TAG, "Reply failure notification for $sessionId not shown: notifications are disabled")
        return
    }
    manager.notify(
        notificationId(sessionId),
        buildReplyFailureNotification(context, sessionId, title, error, replyText, kind),
    )
}
