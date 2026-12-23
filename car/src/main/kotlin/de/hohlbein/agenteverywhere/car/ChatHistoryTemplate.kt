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

internal const val HISTORY_LOAD_OLDER_TITLE = "Load older"
internal const val HISTORY_START_OF_SESSION_TITLE = "Start of session"
private const val HISTORY_LOADING_OLDER_TEXT = "Loading older messages…"
private const val NO_MESSAGES_TITLE = "No messages yet"

// ListTemplate.Builder.build() keeps only the first 100 items.
internal const val HISTORY_MAX_ITEMS = 100
// Library default for ConstraintManager.CONTENT_LIMIT_TYPE_LIST.
internal const val HISTORY_FALLBACK_ROW_LIMIT = 6

internal fun historyRowLimit(listLimit: Int): Int =
    if (listLimit <= 0) HISTORY_FALLBACK_ROW_LIMIT else listLimit.coerceAtMost(HISTORY_MAX_ITEMS)

/** Message rows left after status rows and the top Load older / Start of session row. */
internal fun historyMessageSlots(listLimit: Int, statusCount: Int): Int {
    val limit = historyRowLimit(listLimit)
    val statuses = statusCount.coerceIn(0, limit)
    return (limit - statuses - 1).coerceAtLeast(0)
}

internal data class HistoryWindow(
    /** Newest messages first, limited to the host list window. */
    val messages: List<Message>,
    val hasOlderLoaded: Boolean,
)

/** Messages that render as a non-empty history row; Markdown-only text is skipped. */
internal fun historyVisibleMessages(messages: List<Message>): List<Message> =
    messages.filter { markdownToPlainText(it.text).isNotBlank() }

internal fun historyWindow(
    messages: List<Message>,
    skipped: Int,
    slots: Int,
): HistoryWindow {
    val visible = historyVisibleMessages(messages)
    if (visible.isEmpty() || slots <= 0) return HistoryWindow(emptyList(), false)
    val safeSkipped = skipped.coerceIn(0, (visible.size - 1).coerceAtLeast(0))
    val windowLength = minOf(slots, visible.size - safeSkipped)
    val start = visible.size - safeSkipped - windowLength
    return HistoryWindow(
        messages = visible.subList(start, start + windowLength).reversed(),
        hasOlderLoaded = start > 0,
    )
}

/**
 * Moves the window one page back after a load-older attempt. Prepending older
 * messages leaves the skip count relative to the newest end unchanged; adding the
 * window length that was actually shown ([shownLength], captured before the fetch)
 * lands exactly on the previous window. Using the pre-fetch length keeps a partial
 * window or a status row changing the slot count during the fetch from skipping
 * messages.
 */
internal fun historySkippedAfterLoadOlder(
    messageCount: Int,
    skipped: Int,
    shownLength: Int,
): Int {
    if (messageCount <= 0 || shownLength <= 0) return skipped
    val safeSkipped = skipped.coerceAtLeast(0)
    val advanced = safeSkipped + shownLength
    return if (advanced >= messageCount) safeSkipped else advanced
}

fun buildChatHistoryTemplate(
    title: String,
    messages: List<Message>,
    loading: Boolean = false,
    loadingOlder: Boolean = false,
    hasMoreOlder: Boolean = false,
    error: String? = null,
    onLoadOlder: () -> Unit = {},
    kind: SessionKind = SessionKind.GENERAL,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
    listLimit: Int = HISTORY_FALLBACK_ROW_LIMIT,
    skipped: Int = 0,
): ListTemplate {
    val headerTitle = sessionTitle(title)
    if (loading) return loadingTemplate(headerTitle, status, context)
    val limit = historyRowLimit(listLimit)
    val list = ItemList.Builder()
    val offlineRows = statusRows(status).take(limit)
    offlineRows.forEach { list.addItem(it) }
    val remaining = limit - offlineRows.size
    val visible = historyVisibleMessages(messages)
    if (remaining > 0) {
        if (visible.isEmpty()) {
            val row = Row.Builder().setTitle(NO_MESSAGES_TITLE)
            if (!error.isNullOrBlank()) row.addText(error)
            list.addItem(row.build())
        } else {
            val slots = historyMessageSlots(limit, offlineRows.size)
            val window = historyWindow(messages, skipped, slots)
            val hasOlder = hasMoreOlder || window.hasOlderLoaded
            list.addItem(
                if (hasOlder) {
                    historyLoadOlderRow(loadingOlder, error, onLoadOlder)
                } else {
                    historyStartRow(error)
                },
            )
            window.messages.forEach { list.addItem(historyMessageRow(it, kind)) }
        }
    }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

private fun historyLoadOlderRow(
    loadingOlder: Boolean,
    error: String?,
    onLoadOlder: () -> Unit,
): Row {
    val builder = Row.Builder().setTitle(HISTORY_LOAD_OLDER_TITLE)
    if (loadingOlder) {
        // Keep the title and row count stable while the fetch runs; disabling the
        // row prevents a second tap and changing secondary text is refresh-safe.
        builder.setEnabled(false)
        builder.addText(HISTORY_LOADING_OLDER_TEXT)
    } else {
        if (!error.isNullOrBlank()) builder.addText(error)
        builder.setOnClickListener { onLoadOlder() }
    }
    return builder.build()
}

private fun historyStartRow(error: String?): Row {
    val builder = Row.Builder().setTitle(HISTORY_START_OF_SESSION_TITLE)
    if (!error.isNullOrBlank()) builder.addText(error)
    return builder.build()
}

internal fun historyMessageRow(message: Message, kind: SessionKind = SessionKind.GENERAL): Row =
    Row.Builder()
        .setTitle(messageSenderLabel(message.role, message.agent, kind))
        .addText(markdownToPlainText(message.text))
        .build()
