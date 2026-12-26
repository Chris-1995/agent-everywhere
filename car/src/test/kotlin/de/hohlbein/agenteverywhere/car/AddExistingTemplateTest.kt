package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.AddExistingState
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val doneCallback = object : OnDoneCallback {}

private fun loadedState(
    sessions: List<Session> = emptyList(),
    query: String = "",
    hasMore: Boolean = false,
    loadingMore: Boolean = false,
    error: String? = null,
    unreachable: Boolean = false,
): AddExistingState = AddExistingState(
    sessions = sessions,
    loading = false,
    loadingMore = loadingMore,
    loaded = true,
    error = error,
    hasMore = hasMore,
    query = query,
    unreachable = unreachable,
)

private fun rows(template: SearchTemplate): List<Row> =
    template.itemList!!.items.map { it as Row }

private fun session(index: Int, title: String = "Session $index") = Session(
    id = "ses_$index",
    title = title,
    messages = listOf(Message("assistant", "Preview $index", 1_000L - index)),
    updated = 1_000L - index,
)

class AddExistingTemplateTest {
    @Test
    fun listsServerSessionsWithinTheRowBudgetAndSelectsOne() {
        var picked: String? = null
        val template = buildAddExistingTemplate(
            loadedState((1..8).map { session(it) }),
            onSelect = { picked = it.id },
        )

        assertFalse(template.isShowKeyboardByDefault)
        assertEquals(ADD_EXISTING_SEARCH_HINT, template.searchHint)
        assertNotNull(template.searchCallbackDelegate)
        val rowList = rows(template)
        assertEquals(ADD_EXISTING_MAX_ITEMS, rowList.size)
        assertEquals("Session 1", rowList[0].title.toString())
        val detail = rowList[0].texts.single().toString()
        assertTrue(detail.startsWith("General · "))
        assertTrue(detail.endsWith("Preview 1"))
        assertEquals(ADD_EXISTING_MORE, rowList.last().title.toString())

        rowList[0].onClickDelegate!!.sendClick(doneCallback)
        assertEquals("ses_1", picked)
    }

    @Test
    fun rowTitlesAndPreviewsStayWithinTheHostTextLimits() {
        val longTitle = "A".repeat(200)
        val longPreview = "B".repeat(300)
        val template = buildAddExistingTemplate(
            loadedState(
                listOf(
                    Session(
                        id = "ses_long",
                        title = longTitle,
                        messages = listOf(Message("assistant", longPreview, 1)),
                    ),
                ),
            ),
        )

        val row = rows(template).single()
        val title = row.title.toString()
        val text = row.texts.single().toString()
        assertTrue(title.length <= CAR_PAGE_ROW_TITLE_MAX)
        assertTrue(title.endsWith("…"))
        assertTrue(text.length <= CAR_PAGE_ROW_TEXT_MAX)
        assertTrue(text.endsWith("…"))
    }

    @Test
    fun rowsShowKindAndUpdatedTime() {
        val template = buildAddExistingTemplate(
            loadedState(
                listOf(
                    Session(
                        id = "ses_work",
                        title = "Nightly run",
                        kind = de.hohlbein.agenteverywhere.shared.SessionKind.WORK,
                        updated = 1_700_000_000_000,
                    ),
                ),
            ),
        )

        val detail = rows(template).single().texts.single().toString()
        assertTrue(Regex("^Work · \\d{2}:\\d{2} · No messages yet$").matches(detail))
    }

    @Test
    fun blankTitleAndEmptyPreviewHaveReadableFallbacks() {
        val template = buildAddExistingTemplate(
            loadedState(listOf(Session("ses_blank", ""))),
        )

        val row = rows(template).single()
        assertEquals(ADD_EXISTING_UNTITLED, row.title.toString())
        assertTrue(row.texts.single().toString().endsWith("No messages yet"))
    }

    @Test
    fun loadingStateShowsADisabledLoadingRow() {
        val template = buildAddExistingTemplate(AddExistingState(loading = true))

        val row = rows(template).single()
        assertEquals(ADD_EXISTING_LOADING, row.title.toString())
        assertFalse(row.isEnabled)
    }

    @Test
    fun loadingMoreWithoutMatchesShowsTheLoadingRow() {
        val template = buildAddExistingTemplate(
            loadedState(query = "garden", hasMore = true, loadingMore = true),
        )

        val row = rows(template).single()
        assertEquals(ADD_EXISTING_LOADING, row.title.toString())
        assertFalse(row.isEnabled)
    }

    @Test
    fun emptyStateDistinguishesNoServerSessionsFromNoMatches() {
        val noServer = rows(buildAddExistingTemplate(loadedState()))
        assertEquals(listOf(ADD_EXISTING_NO_SESSIONS), noServer.map { it.title.toString() })

        val noMatches = rows(buildAddExistingTemplate(loadedState(query = "garden")))
        assertEquals(listOf(ADD_EXISTING_NO_RESULTS), noMatches.map { it.title.toString() })
    }

    @Test
    fun reachableErrorShowsRetryRowAndRetryReloads() {
        var retries = 0
        val template = buildAddExistingTemplate(
            loadedState(error = "model unavailable"),
            onRetry = { retries++ },
        )

        val row = rows(template).single()
        assertEquals("model unavailable", row.title.toString())
        assertEquals(ADD_EXISTING_RETRY_HINT, row.texts.single().toString())
        row.onClickDelegate!!.sendClick(doneCallback)
        assertEquals(1, retries)
    }

    @Test
    fun offlineStatusSuppressesTheErrorRow() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val template = buildAddExistingTemplate(
            loadedState(error = "timeout", unreachable = true),
            status = status,
        )

        val rowList = rows(template)
        assertEquals(listOf("Bridge offline"), rowList.map { it.title.toString() })
        assertFalse(rowList.any { it.title.toString() == "timeout" })
    }

    @Test
    fun offlineStatusRowsStillLeaveRoomForLoadedSessions() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)
        val template = buildAddExistingTemplate(
            loadedState((1..6).map { session(it) }),
            status = status,
        )

        val rowList = rows(template)
        assertEquals(
            listOf("Bridge offline", "VPN offline", "Session 1", "Session 2", "Session 3", "More sessions — search to narrow"),
            rowList.map { it.title.toString() },
        )
    }

    @Test
    fun searchChangesAndSubmitsTheQuery() {
        val changes = mutableListOf<String>()
        val template = buildAddExistingTemplate(
            loadedState(query = "garden"),
            query = "garden",
            onQueryChange = { changes += it },
        )

        assertEquals("garden", template.initialSearchText)
        val callback = template.searchCallbackDelegate!!
        callback.sendSearchTextChanged("night", doneCallback)
        callback.sendSearchSubmitted("night", doneCallback)
        assertEquals(listOf("night", "night"), changes)
    }

    @Test
    fun errorOnFailedLoadMoreShowsNoLoadingOrMoreRows() {
        val template = buildAddExistingTemplate(
            loadedState(
                sessions = listOf(session(1, "Garden plan")),
                query = "night",
                hasMore = true,
                error = "model unavailable",
            ),
        )

        val rowList = rows(template)
        assertEquals(
            listOf("model unavailable", ADD_EXISTING_NO_RESULTS),
            rowList.map { it.title.toString() },
        )
    }

    @Test
    fun errorWithVisibleMatchesShowsNoMoreHint() {
        val template = buildAddExistingTemplate(
            loadedState(
                sessions = listOf(session(1, "Garden plan")),
                query = "garden",
                hasMore = true,
                error = "model unavailable",
            ),
        )

        val titles = rows(template).map { it.title.toString() }
        assertFalse(titles.contains(ADD_EXISTING_MORE))
        assertEquals(listOf("model unavailable", "Garden plan"), titles)
    }

    @Test
    fun queryFiltersVisibleRowsByTitle() {
        val sessions = listOf(
            session(1, "Garden plan"),
            session(2, "Nightly run"),
        )
        val template = buildAddExistingTemplate(
            loadedState(sessions = sessions, query = "garden"),
            query = "garden",
        )

        val titles = rows(template).map { it.title.toString() }
        assertEquals(listOf("Garden plan"), titles)
    }
}
