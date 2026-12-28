package de.hohlbein.agenteverywhere.car

import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.filterSessionsByTitle
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

internal const val LOCAL_SESSIONS_SEARCH_HINT = "Search sessions"
internal const val LOCAL_SESSIONS_EMPTY = "No sessions"
internal const val LOCAL_SESSIONS_NO_RESULTS = "No sessions found"

/**
 * Voice-friendly search over the local session list, reached from the truncated-list row
 * when the car host page bound cannot show every stored session.
 */
fun buildLocalSessionsTemplate(
    sessions: List<BridgeSession>,
    query: String = "",
    status: ConnectionStatus = ConnectionStatus(),
    onQueryChange: (String) -> Unit = {},
    onSelect: (BridgeSession) -> Unit = {},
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
        .setSearchHint(LOCAL_SESSIONS_SEARCH_HINT)
        .setShowKeyboardByDefault(false)
    if (query.isNotBlank()) builder.setInitialSearchText(query)

    val rows = mutableListOf<Row>()
    rows += statusRows(status)
    val visible = filterSessionsByTitle(sessions, query)
    when {
        visible.isEmpty() -> rows += Row.Builder()
            .setTitle(
                if (query.isBlank()) LOCAL_SESSIONS_EMPTY else LOCAL_SESSIONS_NO_RESULTS,
            )
            .build()
        else -> {
            val capacity = (ADD_EXISTING_MAX_ITEMS - rows.size).coerceAtLeast(0)
            val needsMore = visible.size > capacity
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
