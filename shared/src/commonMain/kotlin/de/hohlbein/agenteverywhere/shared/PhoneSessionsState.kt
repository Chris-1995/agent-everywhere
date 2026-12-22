package de.hohlbein.agenteverywhere.shared

/**
 * Phone session list and new-session flow over the device-local chat list.
 *
 * `sessions == null` means the first load has not finished yet. A fresh install starts
 * with an empty list; nothing is created automatically. A failed creation clears
 * [creating] and keeps [createError] for a retry.
 */
data class PhoneSessionsState(
    val sessions: List<Session>? = null,
    val loading: Boolean = true,
    val loadError: String? = null,
    val creating: Boolean = false,
    val createError: String? = null,
    val loaded: Boolean = false,
    val unreachable: Boolean = false,
    val pendingDeleteId: String? = null,
) {
    fun startLoad(): PhoneSessionsState =
        copy(
            loading = true,
            loadError = null,
            createError = null,
            unreachable = false,
        )

    fun loaded(list: List<Session>): PhoneSessionsState {
        val previous = sessions.orEmpty().associateBy { it.id }
        val merged = list.map { session ->
            val messages = previous[session.id]?.messages
            if (session.messages.isEmpty() && !messages.isNullOrEmpty()) {
                session.copy(messages = messages)
            } else {
                session
            }
        }
        return copy(
            sessions = merged,
            loading = false,
            loadError = null,
            createError = null,
            loaded = true,
            unreachable = false,
        )
    }

    /** Fill previews from an aggregate list onto rows that are still in the current state. */
    fun previewsLoaded(list: List<Session>): PhoneSessionsState {
        val previews = list.associateBy { it.id }
        return copy(
            sessions = sessions?.map { session ->
                val preview = previews[session.id] ?: return@map session
                session.copy(
                    title = preview.title.ifBlank { session.title },
                    kind = preview.kind,
                    page = preview.lavishPageUrl() ?: session.lavishPageUrl(),
                    pages = preview.pages.ifEmpty { session.pages },
                    updated = if (preview.updated > 0) preview.updated else session.updated,
                    messages = if (preview.messages.isEmpty()) session.messages else preview.messages,
                )
            },
        )
    }

    fun loadFailed(
        message: String,
        unreachable: Boolean = false,
        cached: List<Session> = emptyList(),
    ): PhoneSessionsState = copy(
        // The local list is authoritative even when it is empty: a failed refresh on a
        // fresh install still knows the list has no entries.
        sessions = sessions ?: cached,
        loading = false,
        loaded = false,
        unreachable = unreachable,
        loadError = if (unreachable) null else message,
    )

    fun startCreate(): PhoneSessionsState =
        copy(creating = true, createError = null, unreachable = false)

    fun createFailed(message: String, unreachable: Boolean = false): PhoneSessionsState =
        copy(creating = false, createError = message, unreachable = unreachable)

    fun created(session: Session): PhoneSessionsState =
        withSession(session).copy(
            creating = false,
            createError = null,
        )

    /** Add a session that was opened, created or picked via Add Existing, or refresh it. */
    fun withSession(session: Session): PhoneSessionsState = copy(
        sessions = sessions.orEmpty().let { list ->
            if (list.any { it.id == session.id }) {
                list.map { existing ->
                    if (existing.id == session.id) {
                        existing.copy(
                            title = session.title.ifBlank { existing.title },
                            kind = session.kind,
                            page = session.lavishPageUrl() ?: existing.page,
                            pages = session.pages.ifEmpty { existing.pages },
                            updated = if (session.updated > 0) session.updated else existing.updated,
                            messages = session.messages.ifEmpty { existing.messages },
                        )
                    } else {
                        existing
                    }
                }
            } else {
                list + session
            }
        },
        loading = false,
        loadError = null,
        createError = null,
        loaded = true,
        unreachable = false,
    )

    fun requestDelete(sessionId: String): PhoneSessionsState =
        copy(pendingDeleteId = sessionId)

    fun cancelDelete(): PhoneSessionsState =
        copy(pendingDeleteId = null)

    /** Local removal: only the device-local list entry disappears, the server session stays. */
    fun deleted(sessionId: String): PhoneSessionsState = copy(
        sessions = sessions?.filterNot { it.id == sessionId },
        pendingDeleteId = null,
    )

    fun find(sessionId: String?): Session? =
        sessions?.firstOrNull { it.id == sessionId }
}

const val NO_MESSAGES_PREVIEW = "No messages yet"

/** Formatted, single-line preview runs for the session row. */
fun latestMessagePreviewInlines(messages: List<Message>): List<MarkdownInline>? =
    messages.lastOrNull { it.text.isNotBlank() }
        ?.text
        ?.let(::markdownPreviewInlines)
        ?.takeIf { markdownInlineText(it).isNotEmpty() }
