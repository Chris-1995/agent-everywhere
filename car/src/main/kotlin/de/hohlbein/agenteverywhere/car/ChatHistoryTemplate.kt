package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.markdownToPlainText
import de.hohlbein.agenteverywhere.shared.messageSenderLabel

private const val BACK_TO_CHAT_TITLE = "Back to chat"
private const val NO_MESSAGES_TITLE = "No messages yet"
private const val START_OF_SESSION_TITLE = "Start of session"

// ListTemplate.Builder.build() keeps only the first 100 items.
internal const val HISTORY_MAX_ITEMS = 100

fun buildChatHistoryTemplate(
    title: String,
    messages: List<Message>,
    loading: Boolean = false,
    loadingOlder: Boolean = false,
    hasMoreOlder: Boolean = false,
    error: String? = null,
    onLoadOlder: () -> Unit = {},
    onBack: () -> Unit = {},
    kind: SessionKind = SessionKind.GENERAL,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
): ListTemplate {
    val headerTitle = sessionTitle(title)
    if (loading) return loadingTemplate(headerTitle, status, context)
    val visible = messages.filter { it.text.isNotBlank() }
    val list = ItemList.Builder()
    var fixedRows = 0
    statusRows(status).forEach {
        list.addItem(it)
        fixedRows++
    }
    list.addItem(
        Row.Builder()
            .setTitle(BACK_TO_CHAT_TITLE)
            .setOnClickListener { onBack() }
            .build(),
    )
    fixedRows++
    if (hasMoreOlder) {
        list.addItem(loadOlderRow(loadingOlder, onLoadOlder))
        fixedRows++
    } else if (visible.isNotEmpty()) {
        list.addItem(Row.Builder().setTitle(START_OF_SESSION_TITLE).build())
        fixedRows++
    }
    if (visible.isEmpty()) {
        list.addItem(Row.Builder().setTitle(NO_MESSAGES_TITLE).build())
        fixedRows++
    } else {
        // Keep the newest messages so the start-of-session rows and the error stay visible.
        val messageSlots = HISTORY_MAX_ITEMS - fixedRows - if (error != null) 1 else 0
        visible.takeLast(messageSlots.coerceAtLeast(0))
            .forEach { message -> list.addItem(historyMessageRow(message, kind)) }
    }
    if (error != null) {
        list.addItem(Row.Builder().setTitle(error).build())
    }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

internal fun historyMessageRow(message: Message, kind: SessionKind = SessionKind.GENERAL): Row =
    Row.Builder()
        .setTitle(messageSenderLabel(message.role, message.agent, kind))
        .addText(markdownToPlainText(message.text).ifBlank { message.text })
        .build()
