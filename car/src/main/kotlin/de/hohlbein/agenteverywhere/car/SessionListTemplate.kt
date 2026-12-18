package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.CarText
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

private const val SESSIONS_TITLE = "Sessions"

private val noOpConversationCallback = object : ConversationCallback {
    override fun onMarkAsRead() {}

    override fun onTextReply(replyText: String) {}
}

fun buildSessionListTemplate(
    sessions: List<BridgeSession>,
    loading: Boolean = false,
    error: String? = null,
    status: ConnectionStatus = ConnectionStatus(),
    onSelected: (BridgeSession) -> Unit = {},
    context: Context? = null,
): ListTemplate {
    if (loading) return loadingTemplate(SESSIONS_TITLE, status, context)
    val offlineRows = statusRows(status)
    if (sessions.isEmpty()) {
        val list = ItemList.Builder()
        if (offlineRows.isEmpty()) {
            list.addItem(Row.Builder().setTitle(error ?: "No sessions").build())
        } else {
            offlineRows.forEach { list.addItem(it) }
        }
        return ListTemplate.Builder()
            .setHeader(statusHeader(SESSIONS_TITLE, status, context))
            .setSingleList(list.build())
            .build()
    }
    val list = ItemList.Builder()
        .setOnSelectedListener { index ->
            sessions.getOrNull(index - offlineRows.size)?.let(onSelected)
        }
        .apply {
            offlineRows.forEach { addItem(it) }
            sessions.forEach { addItem(conversationItem(it, context)) }
        }
        .build()
    return ListTemplate.Builder()
        .setHeader(statusHeader(SESSIONS_TITLE, status, context))
        .setSingleList(list)
        .build()
}

private fun conversationItem(session: BridgeSession, context: Context?): ConversationItem {
    val builder = ConversationItem.Builder(
        session.id,
        CarText.create(session.title),
        selfPerson,
        previewMessages(session.messages),
        noOpConversationCallback,
    )
    if (context != null) {
        builder.setIcon(CarTheme.sessionIcon(context, session.kind))
    }
    return builder.build()
}

// ConversationItem rejects an empty message list; the car list preview stays text-only.
private fun previewMessages(messages: List<Message>): List<CarMessage> =
    recentMessages(messages)
        .map(::carMessage)
        .ifEmpty { listOf(placeholderMessage()) }
