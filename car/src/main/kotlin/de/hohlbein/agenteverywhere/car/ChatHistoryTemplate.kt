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
private const val EARLIER_MESSAGES_TITLE = "Earlier messages"
private const val NEWER_MESSAGES_TITLE = "Newer messages"

// ListTemplate.Builder.build() keeps only the first 100 items.
internal const val HISTORY_MAX_ITEMS = 100

// Smaller than the message slots any history template can have (100 minus fixed rows),
// so paging forward keeps an overlap and never skips a loaded message.
internal const val HISTORY_WINDOW_STEP = 80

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
    windowStart: Int = 0,
    onNewer: () -> Unit = {},
    onOlderWindow: () -> Unit = {},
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
    }
    if (visible.isEmpty()) {
        list.addItem(Row.Builder().setTitle(NO_MESSAGES_TITLE).build())
        if (error != null) {
            list.addItem(Row.Builder().setTitle(error).build())
        }
        return ListTemplate.Builder()
            .setHeader(statusHeader(headerTitle, status, context))
            .setSingleList(list.build())
            .build()
    }
    val start = windowStart.coerceIn(0, visible.size - 1)
    if (start > 0) {
        list.addItem(
            Row.Builder()
                .setTitle(EARLIER_MESSAGES_TITLE)
                .setOnClickListener { onOlderWindow() }
                .build(),
        )
        fixedRows++
    }
    val errorRows = if (error != null) 1 else 0
    val baseSlots = (HISTORY_MAX_ITEMS - fixedRows - errorRows).coerceAtLeast(0)
    // A capped window must not claim to be the start of the session.
    val showStart = !hasMoreOlder && start == 0 && visible.size <= baseSlots - 1
    if (showStart) {
        list.addItem(Row.Builder().setTitle(START_OF_SESSION_TITLE).build())
        fixedRows++
    }
    val slots = if (showStart) baseSlots - 1 else baseSlots
    val remaining = visible.size - start
    val showNewer = remaining > slots && slots > 0
    val take = if (showNewer) slots - 1 else slots
    val end = (start + take).coerceAtMost(visible.size)
    for (index in start until end) {
        list.addItem(historyMessageRow(visible[index], kind))
    }
    if (showNewer) {
        list.addItem(
            Row.Builder()
                .setTitle(NEWER_MESSAGES_TITLE)
                .setOnClickListener { onNewer() }
                .build(),
        )
    }
    if (error != null) {
        list.addItem(Row.Builder().setTitle(error).build())
    }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

internal fun historyMessageRow(message: Message, kind: SessionKind = SessionKind.GENERAL): Row {
    val body = markdownToPlainText(message.text).ifBlank { message.text }
    return Row.Builder()
        .setTitle(messageSenderLabel(message.role, message.agent, kind))
        .addText((messageStateMarker(message) ?: "") + body)
        .build()
}
