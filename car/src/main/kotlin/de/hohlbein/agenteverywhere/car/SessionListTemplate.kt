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
private const val NEW_SESSION_TITLE = "New session"

internal sealed interface SessionSelection {
    data object Create : SessionSelection
    data class Open(val index: Int) : SessionSelection
    data object Ignore : SessionSelection
}

// Maps a list index to the row it points at: status rows and the creation error sit above
// the New session row, sessions below it.
internal fun sessionSelection(
    index: Int,
    offlineRowCount: Int,
    hasErrorRow: Boolean,
): SessionSelection {
    val newSessionIndex = offlineRowCount + if (hasErrorRow) 1 else 0
    return when {
        index < 0 || index < offlineRowCount -> SessionSelection.Ignore
        index == newSessionIndex -> SessionSelection.Create
        index > newSessionIndex -> SessionSelection.Open(index - newSessionIndex - 1)
        else -> SessionSelection.Ignore
    }
}

private val noOpConversationCallback = object : ConversationCallback {
    override fun onMarkAsRead() {}

    override fun onTextReply(replyText: String) {}
}

fun buildSessionListTemplate(
    sessions: List<BridgeSession>,
    loading: Boolean = false,
    error: String? = null,
    status: ConnectionStatus = ConnectionStatus(),
    creating: Boolean = false,
    createError: String? = null,
    onCreate: () -> Unit = {},
    onSelected: (BridgeSession) -> Unit = {},
    context: Context? = null,
): ListTemplate {
    if (loading || creating) return loadingTemplate(SESSIONS_TITLE, status, context)
    val offlineRows = statusRows(status)
    if (sessions.isEmpty()) {
        val errorRow = createError?.let { Row.Builder().setTitle(it).build() }
        val hasNewSessionRow = errorRow != null
        val list = ItemList.Builder()
        if (hasNewSessionRow) {
            list.setOnSelectedListener { index ->
                if (sessionSelection(index, offlineRows.size, true) == SessionSelection.Create) {
                    onCreate()
                }
            }
        }
        offlineRows.forEach { list.addItem(it) }
        if (errorRow != null) {
            list.addItem(errorRow)
            list.addItem(newSessionRow())
        } else if (offlineRows.isEmpty()) {
            list.addItem(Row.Builder().setTitle(error ?: "No sessions").build())
        }
        return ListTemplate.Builder()
            .setHeader(statusHeader(SESSIONS_TITLE, status, context))
            .setSingleList(list.build())
            .build()
    }
    val errorRow = createError?.let { Row.Builder().setTitle(it).build() }
    val list = ItemList.Builder()
        .setOnSelectedListener { index ->
            when (val selection = sessionSelection(index, offlineRows.size, errorRow != null)) {
                SessionSelection.Create -> onCreate()
                is SessionSelection.Open -> sessions.getOrNull(selection.index)?.let(onSelected)
                SessionSelection.Ignore -> Unit
            }
        }
        .apply {
            offlineRows.forEach { addItem(it) }
            if (errorRow != null) addItem(errorRow)
            addItem(newSessionRow())
            sessions.forEach { addItem(conversationItem(it, context)) }
        }
        .build()
    return ListTemplate.Builder()
        .setHeader(statusHeader(SESSIONS_TITLE, status, context))
        .setSingleList(list)
        .build()
}

private fun newSessionRow(): Row =
    Row.Builder()
        .setTitle(NEW_SESSION_TITLE)
        .build()

private fun conversationItem(session: BridgeSession, context: Context?): ConversationItem {
    val builder = ConversationItem.Builder(
        session.id,
        CarText.create(sessionTitle(session.title)),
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
