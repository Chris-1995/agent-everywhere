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
import de.hohlbein.agenteverywhere.shared.CHAT_TURNS
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.activityLine

internal const val LOAD_OLDER_TITLE = "Load older messages"
internal const val LOADING_OLDER_TITLE = "Loading older messages…"
internal const val MESSAGE_HISTORY_TITLE = "Message history"
internal const val OPEN_PAGE_TITLE = "Open Lavish page"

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
    loadingOlder: Boolean = false,
    onLoadOlder: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    pageTitle: String? = null,
    onOpenPage: () -> Unit = {},
): ListTemplate {
    val headerTitle = sessionTitle(title)
    if (loading) return loadingTemplate(headerTitle, status, context)
    val turns = recentMessages(messages).map(::carMessage)
    val hasHistory = messages.count { it.text.isNotBlank() } > CHAT_TURNS
    val list = ItemList.Builder()
    statusRows(status).forEach { list.addItem(it) }
    if (hasMoreOlder) {
        list.addItem(loadOlderRow(loadingOlder, onLoadOlder))
    }
    if (pageTitle != null) {
        val pageRow = Row.Builder()
            .setTitle(OPEN_PAGE_TITLE)
            .setOnClickListener { onOpenPage() }
        val detail = pageTitle.trim()
        if (detail.isNotEmpty()) pageRow.addText(detail.take(80))
        list.addItem(pageRow.build())
    }
    if (hasHistory) {
        list.addItem(
            Row.Builder()
                .setTitle(MESSAGE_HISTORY_TITLE)
                .setOnClickListener { onOpenHistory() }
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

internal fun loadOlderRow(loadingOlder: Boolean, onLoadOlder: () -> Unit): Row =
    if (loadingOlder) {
        // The template has no pull gesture; a disabled loading row shows progress and
        // prevents a second tap while the bridge fetch runs.
        Row.Builder()
            .setTitle(LOADING_OLDER_TITLE)
            .setEnabled(false)
            .build()
    } else {
        Row.Builder()
            .setTitle(LOAD_OLDER_TITLE)
            .setOnClickListener { onLoadOlder() }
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
