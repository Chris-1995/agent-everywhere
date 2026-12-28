package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ADD_EXISTING_PAGE_SIZE = 20
const val ADD_EXISTING_PREFETCH = 5
private const val ADD_EXISTING_ERROR = "Could not load sessions"

/** State of the Add Existing popup: paged server sessions, title search and load states. */
data class AddExistingState(
    val sessions: List<Session> = emptyList(),
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = true,
    val query: String = "",
    val unreachable: Boolean = false,
) {
    val visibleSessions: List<Session>
        get() = filterSessionsByTitle(sessions, query)

    /**
     * True when no row matches and no more pages can change that: either the server list
     * is exhausted, or no search is active and no rows were returned.
     */
    val empty: Boolean
        get() = loaded && !loading && error == null && visibleSessions.isEmpty() &&
            (!hasMore || query.isBlank())
}

fun filterSessionsByTitle(sessions: List<Session>, query: String): List<Session> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return sessions
    return sessions.filter { it.title.lowercase().contains(needle) }
}

/**
 * Loads Add Existing pages from the server, newest first. A page is
 * [ADD_EXISTING_PAGE_SIZE] rows; the UI asks for the next page when the list nears its end.
 */
class AddExistingFlow(
    private val client: ServerSessionsApi,
    private val scope: CoroutineScope,
    private val pageSize: Int = ADD_EXISTING_PAGE_SIZE,
    private val onState: (AddExistingState) -> Unit = {},
) {
    var state: AddExistingState = AddExistingState()
        private set
    private var generation = 0

    private fun update(next: AddExistingState) {
        state = next
        onState(next)
    }

    fun load() {
        val token = ++generation
        update(AddExistingState(loading = true, query = state.query))
        scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    client.serverSessions(limit = pageSize, offset = 0, historyLimit = 1)
                }
            }
            if (token != generation) return@launch
            result.fold(
                onSuccess = { page ->
                    update(
                        state.copy(
                            sessions = page.sortedByDescending { it.updated },
                            loading = false,
                            loadingMore = false,
                            loaded = true,
                            error = null,
                            hasMore = page.size >= pageSize,
                            unreachable = false,
                        ),
                    )
                    maybeLoadMoreForQuery()
                },
                onFailure = { error ->
                    update(
                        state.copy(
                            loading = false,
                            loadingMore = false,
                            loaded = true,
                            error = error.message?.takeIf { it.isNotBlank() }
                                ?: ADD_EXISTING_ERROR,
                            unreachable = error.isBridgeUnreachable(),
                        ),
                    )
                },
            )
        }
    }

    fun loadMore() {
        if (state.loading || state.loadingMore || !state.hasMore) return
        val token = generation
        val offset = state.sessions.size
        update(state.copy(loadingMore = true, error = null, unreachable = false))
        scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    client.serverSessions(limit = pageSize, offset = offset, historyLimit = 1)
                }
            }
            if (token != generation) return@launch
            result.fold(
                onSuccess = { page ->
                    val merged = (state.sessions + page)
                        .distinctBy { it.id }
                        .sortedByDescending { it.updated }
                    update(
                        state.copy(
                            sessions = merged,
                            loadingMore = false,
                            error = null,
                            hasMore = page.size >= pageSize,
                            unreachable = false,
                        ),
                    )
                    maybeLoadMoreForQuery()
                },
                onFailure = { error ->
                    update(
                        state.copy(
                            loadingMore = false,
                            error = error.message?.takeIf { it.isNotBlank() }
                                ?: ADD_EXISTING_ERROR,
                            unreachable = error.isBridgeUnreachable(),
                        ),
                    )
                },
            )
        }
    }

    fun retry() {
        if (state.sessions.isEmpty()) load() else loadMore()
    }

    fun setQuery(query: String) {
        update(state.copy(query = query))
        maybeLoadMoreForQuery()
    }

    // A search can match a session on a page that is not loaded yet, so keep fetching
    // while the query has fewer loaded matches than the prefetch threshold.
    private fun maybeLoadMoreForQuery() {
        if (state.query.isBlank() || !state.hasMore || state.loading ||
            state.loadingMore || state.error != null
        ) {
            return
        }
        if (filterSessionsByTitle(state.sessions, state.query).size < ADD_EXISTING_PREFETCH) {
            loadMore()
        }
    }
}
