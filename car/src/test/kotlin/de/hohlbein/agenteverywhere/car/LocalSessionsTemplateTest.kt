package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val localDoneCallback = object : OnDoneCallback {}

private fun localRows(template: SearchTemplate): List<Row> =
    template.itemList!!.items.map { it as Row }

private fun localSession(index: Int, title: String = "Session $index") = Session(
    id = "ses_$index",
    title = title,
    messages = listOf(Message("assistant", "Preview $index", 1_000L - index)),
    updated = 1_000L - index,
)

class LocalSessionsTemplateTest {
    @Test
    fun listsLocalSessionsWithinTheRowBudgetAndSelectsOne() {
        var picked: String? = null
        val template = buildLocalSessionsTemplate(
            sessions = (1..8).map { localSession(it) },
            onSelect = { picked = it.id },
        )

        assertFalse(template.isShowKeyboardByDefault)
        assertEquals(LOCAL_SESSIONS_SEARCH_HINT, template.searchHint)
        val rowList = localRows(template)
        assertEquals(ADD_EXISTING_MAX_ITEMS, rowList.size)
        assertEquals("Session 1", rowList[0].title.toString())
        assertTrue(rowList[0].texts.single().toString().contains("Preview 1"))
        assertEquals(ADD_EXISTING_MORE, rowList.last().title.toString())

        rowList[0].onClickDelegate!!.sendClick(localDoneCallback)
        assertEquals("ses_1", picked)
    }

    @Test
    fun queryFiltersLocalSessions() {
        val template = buildLocalSessionsTemplate(
            sessions = listOf(
                localSession(1, "Garden plan"),
                localSession(2, "Nightly run"),
            ),
            query = "garden",
        )

        assertEquals(listOf("Garden plan"), localRows(template).map { it.title.toString() })
    }

    @Test
    fun emptyLabelsDistinguishNoSessionsFromNoMatches() {
        assertEquals(
            listOf(LOCAL_SESSIONS_EMPTY),
            localRows(buildLocalSessionsTemplate(emptyList())).map { it.title.toString() },
        )
        assertEquals(
            listOf(LOCAL_SESSIONS_NO_RESULTS),
            localRows(
                buildLocalSessionsTemplate(
                    sessions = listOf(localSession(1, "Garden plan")),
                    query = "night",
                ),
            ).map { it.title.toString() },
        )
    }

    @Test
    fun statusRowsLeaveRoomForLocalSessions() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)
        val template = buildLocalSessionsTemplate(
            sessions = (1..6).map { localSession(it) },
            status = status,
        )

        val titles = localRows(template).map { it.title.toString() }
        assertEquals(
            listOf(
                "Bridge offline",
                "VPN offline",
                "Session 1",
                "Session 2",
                "Session 3",
                ADD_EXISTING_MORE,
            ),
            titles,
        )
    }

    @Test
    fun searchCallbacksForwardTheQuery() {
        val changes = mutableListOf<String>()
        val template = buildLocalSessionsTemplate(
            sessions = listOf(localSession(1, "Garden plan")),
            onQueryChange = { changes += it },
        )

        val callback = template.searchCallbackDelegate!!
        callback.sendSearchTextChanged("garden", localDoneCallback)
        callback.sendSearchSubmitted("garden", localDoneCallback)
        assertEquals(listOf("garden", "garden"), changes)
    }
}
