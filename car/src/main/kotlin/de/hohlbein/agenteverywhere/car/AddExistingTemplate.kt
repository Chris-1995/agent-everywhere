package de.hohlbein.agenteverywhere.car

import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.AddExistingState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.markdownToPlainText
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val ADD_EXISTING_SEARCH_HINT = "Search sessions"
internal const val ADD_EXISTING_LOADING = "Loading sessions"
internal const val ADD_EXISTING_NO_SESSIONS = "No server sessions"
internal const val ADD_EXISTING_NO_RESULTS = "No sessions found"
internal const val ADD_EXISTING_RETRY_HINT = "Tap to retry"
internal const val ADD_EXISTING_MORE = "More sessions — search to narrow"
internal const val ADD_EXISTING_UNTITLED = "Untitled session"
// The car host drops list items past the sixth row.
internal const val ADD_EXISTING_MAX_ITEMS = 6

/**
 * Server session picker for the car: a voice-friendly SearchTemplate listing server
 * sessions newest first, filtered by title and capped at the host's six-row limit.
 */
fun buildAddExistingTemplate(
    state: AddExistingState,
    query: String = state.query,
    status: ConnectionStatus = ConnectionStatus(),
    onQueryChange: (String) -> Unit = {},
    onSelect: (BridgeSession) -> Unit = {},
    onRetry: () -> Unit = {},
): SearchTemplate {
    val callback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) {
            onQueryChange(searchText)
        }

        override fun onSearchSubmitted(searchText: String) {
            onQueryChange(searchText)
        }
    }
    val builder = SearchTemplate.Builder(callback)
        .setHeaderAction(Action.BACK)
        .setSearchHint(ADD_EXISTING_SEARCH_HINT)
        .setShowKeyboardByDefault(false)
    if (query.isNotBlank()) builder.setInitialSearchText(query)

    val rows = mutableListOf<Row>()
    rows += statusRows(status)
    val showError = state.error != null && !status.offline
    state.error?.takeIf { showError }?.let { message ->
        rows += Row.Builder()
            .setTitle(carRowText(message, CAR_PAGE_ROW_TITLE_MAX))
            .addText(ADD_EXISTING_RETRY_HINT)
            .setOnClickListener { onRetry() }
            .build()
    }
    val visible = state.visibleSessions
    when {
        status.offline && visible.isEmpty() -> Unit
        state.loading && state.sessions.isEmpty() -> rows += loadingRow()
        visible.isEmpty() && (state.loading || state.loadingMore) -> rows += loadingRow()
        showError && state.sessions.isEmpty() -> Unit
        visible.isEmpty() && state.hasMore && !showError -> rows += loadingRow()
        visible.isEmpty() -> rows += Row.Builder()
            .setTitle(
                if (query.isBlank()) ADD_EXISTING_NO_SESSIONS else ADD_EXISTING_NO_RESULTS,
            )
            .build()
        else -> {
            val capacity = (ADD_EXISTING_MAX_ITEMS - rows.size).coerceAtLeast(0)
            val needsMore = visible.size > capacity ||
                (!showError && (state.hasMore || state.loadingMore))
            val showMore = needsMore && capacity > 1
            val take = if (showMore) capacity - 1 else capacity
            visible.take(take).forEach { session ->
                rows += sessionRow(session, onSelect)
            }
            if (showMore) {
                rows += Row.Builder().setTitle(ADD_EXISTING_MORE).build()
            }
        }
    }
    val list = ItemList.Builder()
    rows.take(ADD_EXISTING_MAX_ITEMS).forEach { list.addItem(it) }
    return builder.setItemList(list.build()).build()
}

private fun loadingRow(): Row =
    Row.Builder()
        .setTitle(ADD_EXISTING_LOADING)
        .setEnabled(false)
        .build()

private val SESSION_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun sessionKindLabel(kind: SessionKind): String = when (kind) {
    SessionKind.GENERAL -> "General"
    SessionKind.DECISION -> "Decision"
    SessionKind.WORK -> "Work"
    SessionKind.FACTORY -> "Factory"
}

private fun sessionTimeLabel(updated: Long): String? =
    updated.takeIf { it > 0 }?.let {
        SESSION_TIME_FORMAT.withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(it))
    }

internal fun sessionRow(
    session: BridgeSession,
    onSelect: (BridgeSession) -> Unit,
): Row {
    val title = carRowText(
        session.title.ifBlank { ADD_EXISTING_UNTITLED },
        CAR_PAGE_ROW_TITLE_MAX,
    )
    val preview = session.messages.lastOrNull { it.text.isNotBlank() }
        ?.let { markdownToPlainText(it.text).ifBlank { it.text } }
        ?.takeIf { it.isNotBlank() }
        ?: NO_MESSAGES_PREVIEW
    val detail = listOfNotNull(
        sessionKindLabel(session.kind),
        sessionTimeLabel(session.updated),
        preview,
    ).joinToString(" · ")
    return Row.Builder()
        .setTitle(title)
        .addText(carRowText(detail, CAR_PAGE_ROW_TEXT_MAX))
        .setOnClickListener { onSelect(session) }
        .build()
}
