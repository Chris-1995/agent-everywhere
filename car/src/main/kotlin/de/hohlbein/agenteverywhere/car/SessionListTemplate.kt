package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.CarText
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

private const val SESSIONS_TITLE = "Sessions"
private const val NEW_SESSION_TITLE = "New session"
internal const val ADD_EXISTING_TITLE = "Add Existing"
private const val REMOVE_TITLE = "Remove from list?"
internal const val NOTIFICATION_HINT =
    "Allow notifications on the phone to hear answers while away"
// The car host drops list items past the sixth row.
internal const val SESSION_LIST_MAX_ITEMS = 6
internal const val SESSION_LIST_MORE = "More sessions — remove one to see the rest"

internal sealed interface SessionSelection {
    data object Create : SessionSelection
    data object AddExisting : SessionSelection
    data object Retry : SessionSelection
    data class Open(val index: Int) : SessionSelection
    data object Ignore : SessionSelection
}

// Maps a list index to the row it points at: status rows, the load error with its Retry
// row and the creation error sit above the New session and Add Existing rows, sessions
// below them.
internal fun sessionSelection(
    index: Int,
    offlineRowCount: Int,
    hasErrorRow: Boolean,
    hasLoadErrorRow: Boolean = false,
    visibleSessions: Int = Int.MAX_VALUE,
    hintRowCount: Int = 0,
): SessionSelection {
    val loadErrorRowCount = if (hasLoadErrorRow) 2 else 0
    val topRowCount = offlineRowCount + hintRowCount
    val newSessionIndex = topRowCount + loadErrorRowCount + if (hasErrorRow) 1 else 0
    val addExistingIndex = newSessionIndex + 1
    val sessionIndex = index - addExistingIndex - 1
    return when {
        index < 0 || index < topRowCount -> SessionSelection.Ignore
        hasLoadErrorRow && index == topRowCount + 1 -> SessionSelection.Retry
        index == newSessionIndex -> SessionSelection.Create
        index == addExistingIndex -> SessionSelection.AddExisting
        index > addExistingIndex && sessionIndex < visibleSessions ->
            SessionSelection.Open(sessionIndex)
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
    onRetry: () -> Unit = {},
    status: ConnectionStatus = ConnectionStatus(),
    creating: Boolean = false,
    createError: String? = null,
    onCreate: () -> Unit = {},
    onAddExisting: () -> Unit = {},
    onSelected: (BridgeSession) -> Unit = {},
    onDelete: (BridgeSession) -> Unit = {},
    context: Context? = null,
    notificationsEnabled: Boolean = true,
): ListTemplate {
    if (loading || creating) return loadingTemplate(SESSIONS_TITLE, status, context)
    val offlineRows = statusRows(status)
    val hintRows = if (notificationsEnabled) {
        emptyList()
    } else {
        listOf(Row.Builder().setTitle(NOTIFICATION_HINT).build())
    }
    val loadErrorRows = if (error != null && offlineRows.isEmpty()) {
        reloadErrorRows(error)
    } else {
        emptyList()
    }
    val hasLoadErrorRow = loadErrorRows.isNotEmpty()
    if (sessions.isEmpty()) {
        val createErrorRow = createError?.let { Row.Builder().setTitle(it).build() }
        val topRows = offlineRows + hintRows + loadErrorRows + listOfNotNull(createErrorRow)
        val showNewSession = loadErrorRows.isEmpty() && (offlineRows.isEmpty() || createErrorRow != null)
        val list = ItemList.Builder()
        if (showNewSession || hasLoadErrorRow) {
            list.setOnSelectedListener { index ->
                when (
                    sessionSelection(
                        index,
                        offlineRows.size,
                        hasErrorRow = createErrorRow != null,
                        hasLoadErrorRow = hasLoadErrorRow,
                        hintRowCount = hintRows.size,
                    )
                ) {
                    SessionSelection.Create -> onCreate()
                    SessionSelection.AddExisting -> onAddExisting()
                    SessionSelection.Retry -> onRetry()
                    else -> Unit
                }
            }
        }
        topRows.forEach { list.addItem(it) }
        if (showNewSession) {
            list.addItem(newSessionRow())
            list.addItem(addExistingRow(enabled = !status.offline))
        } else if (topRows.isEmpty()) {
            list.addItem(Row.Builder().setTitle(error ?: "No sessions").build())
        }
        return ListTemplate.Builder()
            .setHeader(statusHeader(SESSIONS_TITLE, status, context))
            .setSingleList(list.build())
            .build()
    }
    val createErrorRow = createError?.let { Row.Builder().setTitle(it).build() }
    val topRows = offlineRows + hintRows + loadErrorRows + listOfNotNull(createErrorRow)
    val capacity = (SESSION_LIST_MAX_ITEMS - topRows.size - 2).coerceAtLeast(0)
    val needsMore = sessions.size > capacity
    val showMore = needsMore && capacity > 1
    val take = if (showMore) capacity - 1 else capacity
    val list = ItemList.Builder()
        .setOnSelectedListener { index ->
            when (
                val selection = sessionSelection(
                    index,
                    offlineRows.size,
                    hasErrorRow = createErrorRow != null,
                    hasLoadErrorRow = hasLoadErrorRow,
                    visibleSessions = take,
                    hintRowCount = hintRows.size,
                )
            ) {
                SessionSelection.Create -> onCreate()
                SessionSelection.AddExisting -> onAddExisting()
                SessionSelection.Retry -> onRetry()
                is SessionSelection.Open -> sessions.getOrNull(selection.index)?.let(onSelected)
                SessionSelection.Ignore -> Unit
            }
        }
        .apply {
            topRows.forEach { addItem(it) }
            addItem(newSessionRow())
            addItem(addExistingRow(enabled = !status.offline))
            sessions.take(take).forEach { addItem(conversationItem(it, context, onDelete)) }
            if (showMore) {
                addItem(Row.Builder().setTitle(SESSION_LIST_MORE).build())
            }
        }
        .build()
    return ListTemplate.Builder()
        .setHeader(statusHeader(SESSIONS_TITLE, status, context))
        .setSingleList(list)
        .build()
}

// The Retry row is routed through the list's selection listener: Car App rejects a list
// that has both a selection listener and a row with its own click listener.
private fun reloadErrorRows(error: String): List<Row> =
    listOf(
        Row.Builder().setTitle(error).build(),
        Row.Builder().setTitle("Retry").build(),
    )

fun buildDeleteConfirmationTemplate(
    session: BridgeSession,
    status: ConnectionStatus = ConnectionStatus(),
    onConfirm: () -> Unit = {},
    onCancel: () -> Unit = {},
    context: Context? = null,
): ListTemplate {
    val rows = mutableListOf<Row>()
    rows += statusRows(status)
    val title = sessionTitle(session.title)
    if (title.isNotBlank()) {
        rows += Row.Builder().setTitle(title).build()
    }
    rows += Row.Builder()
        .setTitle("Remove")
        .setOnClickListener { onConfirm() }
        .build()
    rows += Row.Builder()
        .setTitle("Cancel")
        .setOnClickListener { onCancel() }
        .build()
    val list = ItemList.Builder()
    rows.forEach { list.addItem(it) }
    return ListTemplate.Builder()
        .setHeader(statusHeader(REMOVE_TITLE, status, context))
        .setSingleList(list.build())
        .build()
}

private fun newSessionRow(): Row =
    Row.Builder()
        .setTitle(NEW_SESSION_TITLE)
        .build()

private fun addExistingRow(enabled: Boolean): Row =
    Row.Builder()
        .setTitle(ADD_EXISTING_TITLE)
        .setEnabled(enabled)
        .build()

private fun conversationItem(
    session: BridgeSession,
    context: Context?,
    onDelete: (BridgeSession) -> Unit,
): ConversationItem {
    val builder = ConversationItem.Builder(
        session.id,
        CarText.create(sessionTitle(session.title)),
        selfPerson,
        previewMessages(session.messages),
        noOpConversationCallback,
    )
    if (context != null) {
        builder.setIcon(CarTheme.sessionIcon(context, session.kind))
        builder.addAction(
            Action.Builder()
                .setIcon(CarTheme.icon(context, R.drawable.ic_delete, CarTheme.danger))
                .setTitle("Remove")
                .setOnClickListener { onDelete(session) }
                .build(),
        )
    }
    return builder.build()
}

// ConversationItem rejects an empty message list; the car list preview stays text-only.
private fun previewMessages(messages: List<Message>): List<CarMessage> =
    recentMessages(messages)
        .map(::carMessage)
        .ifEmpty { listOf(placeholderMessage()) }
