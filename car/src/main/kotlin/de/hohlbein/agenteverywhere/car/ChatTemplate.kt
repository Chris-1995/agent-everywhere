package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.CarText
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.core.app.Person
import de.hohlbein.agenteverywhere.shared.Message

private const val CHAT_TURNS = 5

private val chatSelf = Person.Builder().setName("Me").setKey("me").build()

private val chatAgent = Person.Builder().setName("Agent").setKey("agent").build()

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
): ListTemplate {
    if (loading) {
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(title).build())
            .setLoading(true)
            .build()
    }
    val turns = messages.filter { it.text.isNotBlank() }.takeLast(CHAT_TURNS)
    val list = ItemList.Builder()
    if (turns.isNotEmpty()) {
        list.addItem(conversationItem(sessionId, title, turns, onReply))
    }
    if (error != null) {
        list.addItem(Row.Builder().setTitle(error).build())
    }
    if (turns.isEmpty() && error == null) {
        list.addItem(Row.Builder().setTitle("No messages yet").build())
    }
    return ListTemplate.Builder()
        .setHeader(Header.Builder().setTitle(title).build())
        .setSingleList(list.build())
        .build()
}

private fun conversationItem(
    sessionId: String,
    title: String,
    turns: List<Message>,
    onReply: (String) -> Unit,
): ConversationItem {
    return ConversationItem.Builder(
        sessionId,
        CarText.create(title),
        chatSelf,
        turns.map(::carMessage),
        chatCallback(onReply),
    ).build()
}

private fun carMessage(message: Message): CarMessage {
    return CarMessage.Builder()
        .setSender(if (message.role == "user") chatSelf else chatAgent)
        .setBody(CarText.create(message.text))
        .setReceivedTimeEpochMillis(message.time)
        .setRead(true)
        .build()
}
