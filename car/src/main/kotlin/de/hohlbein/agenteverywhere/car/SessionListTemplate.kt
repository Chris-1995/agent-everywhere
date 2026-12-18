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
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

private const val SESSIONS_TITLE = "Sessions"

private val selfPerson = Person.Builder().setName("Me").setKey("me").build()

private val noOpConversationCallback = object : ConversationCallback {
    override fun onMarkAsRead() {}

    override fun onTextReply(replyText: String) {}
}

fun buildSessionListTemplate(
    sessions: List<BridgeSession>,
    loading: Boolean = false,
    error: String? = null,
    onSelected: (BridgeSession) -> Unit = {},
): ListTemplate {
    if (loading) {
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setTitle(SESSIONS_TITLE).build())
            .setLoading(true)
            .build()
    }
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
        .apply { sessions.forEach { addItem(conversationItem(it)) } }
        .build()
    return ListTemplate.Builder()
        .setHeader(Header.Builder().setTitle(SESSIONS_TITLE).build())
        .setSingleList(list)
        .build()
}

private fun conversationItem(session: BridgeSession): ConversationItem {
    return ConversationItem.Builder(
        session.id,
        CarText.create(session.title),
        selfPerson,
        previewMessages(session.messages),
        noOpConversationCallback,
    ).build()
}

// ConversationItem rejects an empty message list; the car list preview stays text-only.
private fun previewMessages(messages: List<Message>): List<CarMessage> =
    messages.takeLast(5)
        .filter { it.text.isNotBlank() }
        .map { message ->
            CarMessage.Builder()
                .setBody(CarText.create(message.text))
                .setReceivedTimeEpochMillis(message.time)
                .setRead(true)
                .build()
        }
        .ifEmpty {
            listOf(
                CarMessage.Builder()
                    .setBody(CarText.create("No messages yet"))
                    .build(),
            )
        }
