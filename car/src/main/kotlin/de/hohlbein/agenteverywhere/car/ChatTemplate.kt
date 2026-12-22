package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.CarText
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ActivityState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.activityLine

fun chatCallback(onReply: (String) -> Unit): ConversationCallback =
    object : ConversationCallback {
        override fun onMarkAsRead() {}

        override fun onTextReply(replyText: String) {
            onReply(replyText)
        }
    }

fun buildChatTemplate(
    sessionId: String,
    title: String,
    messages: List<Message>,
    loading: Boolean = false,
    error: String? = null,
    onReply: (String) -> Unit = {},
    kind: SessionKind = SessionKind.GENERAL,
    context: Context? = null,
    status: ConnectionStatus = ConnectionStatus(),
    activity: ActivityState = ActivityState.None,
    hasMoreOlder: Boolean = false,
    onLoadOlder: () -> Unit = {},
): ListTemplate {
    val headerTitle = sessionTitle(title)
    if (loading) return loadingTemplate(headerTitle, status, context)
    val turns = messages.filter { it.text.isNotBlank() }.map(::carMessage)
    val list = ItemList.Builder()
    statusRows(status).forEach { list.addItem(it) }
    if (hasMoreOlder) {
        list.addItem(
            Row.Builder()
                .setTitle("Load older messages")
                .setOnClickListener { onLoadOlder() }
                .build(),
        )
    }
    list.addItem(
        conversationItem(
            sessionId,
            headerTitle,
            turns.ifEmpty { listOf(placeholderMessage()) },
            onReply,
            kind,
            context,
        ),
    )
    activityLine(activity)?.let { line ->
        list.addItem(Row.Builder().setTitle(line).build())
    }
    if (error != null) {
        list.addItem(Row.Builder().setTitle(error).build())
    }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

private fun conversationItem(
    sessionId: String,
    title: String,
    messages: List<CarMessage>,
    onReply: (String) -> Unit,
    kind: SessionKind,
    context: Context?,
): ConversationItem {
    val builder = ConversationItem.Builder(
        sessionId,
        CarText.create(title),
        selfPerson,
        messages,
        chatCallback(onReply),
    )
    if (context != null) {
        builder.setIcon(CarTheme.sessionIcon(context, kind))
    }
    return builder.build()
}
