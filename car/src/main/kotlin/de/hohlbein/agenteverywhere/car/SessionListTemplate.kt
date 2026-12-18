package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.CarText
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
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
    onSelected: (BridgeSession) -> Unit = {},
    context: Context? = null,
): ListTemplate {
    if (loading) return loadingTemplate(SESSIONS_TITLE)
    if (sessions.isEmpty()) {
        val hint = error ?: "No sessions"
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(SESSIONS_TITLE).build())
            .setSingleList(
                ItemList.Builder()
                    .addItem(Row.Builder().setTitle(hint).build())
                    .build(),
            )
            .build()
    }
    val list = ItemList.Builder()
        .setOnSelectedListener { index ->
            sessions.getOrNull(index)?.let(onSelected)
        }
        .apply { sessions.forEach { addItem(conversationItem(it, context)) } }
        .build()
    return ListTemplate.Builder()
        .setHeader(Header.Builder().setTitle(SESSIONS_TITLE).build())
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
