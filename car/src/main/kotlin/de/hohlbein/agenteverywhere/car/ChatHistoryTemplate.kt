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
    /** Stable key of the oldest message in this window, used as the next page boundary. */
    val oldestKey: String? = null,
)

/** Messages that render as a non-empty history row; Markdown-only text is skipped. */
internal fun historyVisibleMessages(messages: List<Message>): List<Message> =
    messages.filter { markdownToPlainText(it.text).isNotBlank() }

private fun historyMessageBaseKey(message: Message): String =
    "${message.role}|${message.time}|${message.text.hashCode()}"

/**
 * Stable keys for visible messages in oldest-first order. The occurrence suffix
 * separates repeated role/time/text turns and is counted from the oldest side, so
 * prepending an older page leaves existing keys stable.
 */
internal fun historyMessageKeys(visible: List<Message>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return visible.map { message ->
        val base = historyMessageBaseKey(message)
        val occurrence = seen[base] ?: 0
        seen[base] = occurrence + 1
        if (occurrence == 0) base else "$base#$occurrence"
    }
}

/**
 * Window ending just before [olderThan] (exclusive), newest first. A null or unknown
 * boundary means the newest window. Anchoring to the oldest displayed message keeps
 * new messages at the newest end from shifting the next older page into duplicates.
 */
internal fun historyWindow(
    messages: List<Message>,
    olderThan: String? = null,
    slots: Int,
): HistoryWindow {
    val visible = historyVisibleMessages(messages)
    if (visible.isEmpty() || slots <= 0) return HistoryWindow(emptyList(), false)
    val keys = historyMessageKeys(visible)
    val anchorIndex = olderThan?.let { keys.indexOf(it) } ?: -1
    val end = if (olderThan != null && anchorIndex >= 0) anchorIndex else visible.size
    val start = (end - slots).coerceAtLeast(0)
    if (end <= start) return HistoryWindow(emptyList(), false)
    return HistoryWindow(
        messages = visible.subList(start, end).reversed(),
        hasOlderLoaded = start > 0,
        oldestKey = keys[start],
    )
}

internal data class HistoryOlderStep(
    /** Key of the oldest shown message; the next window holds messages older than it. */
    val boundary: String,
    /** True when messages older than [boundary] are already loaded in the shared state. */
    val hasOlderLoaded: Boolean,
)

/**
 * Paging state for the history screen anchored to the oldest displayed message.
 * [window] records what was last rendered and [nextOlderStep] derives the next
 * boundary from that anchor, so messages arriving at the newest end cannot shift
 * the older page into an already shown message.
 */
internal class HistoryPaging {
    private var boundary: String? = null
    private var shownOldest: String? = null

    val olderThan: String? get() = boundary

    fun window(messages: List<Message>, slots: Int): HistoryWindow {
        val keys = historyMessageKeys(historyVisibleMessages(messages))
        val boundaryIndex = boundary?.let { keys.indexOf(it) } ?: -1
        if (boundary != null && boundaryIndex <= 0) boundary = null
        val window = historyWindow(messages, boundary, slots)
        shownOldest = window.oldestKey
        return window
    }

    fun nextOlderStep(messages: List<Message>, slots: Int): HistoryOlderStep? {
        val visible = historyVisibleMessages(messages)
        if (visible.isEmpty() || slots <= 0) return null
        val keys = historyMessageKeys(visible)
        val target = shownOldest?.takeIf { it in keys }
            ?: historyWindow(messages, boundary, slots).oldestKey
            ?: return null
        val index = keys.indexOf(target)
        if (index < 0) return null
        return HistoryOlderStep(target, hasOlderLoaded = index > 0)
    }

    /** Advances to [target] only when the loaded history has messages older than it. */
    fun advanceTo(messages: List<Message>, target: String): Boolean {
        val keys = historyMessageKeys(historyVisibleMessages(messages))
        if (keys.indexOf(target) <= 0) return false
        boundary = target
        return true
    }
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
    olderThan: String? = null,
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
            val window = historyWindow(messages, olderThan, slots)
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
        .addText((messageStateMarker(message) ?: "") + markdownToPlainText(message.text))
        .build()
