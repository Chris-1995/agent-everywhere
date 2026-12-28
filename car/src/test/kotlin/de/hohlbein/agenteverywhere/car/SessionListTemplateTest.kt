package de.hohlbein.agenteverywhere.car

import android.content.ContextWrapper
import android.content.res.Resources
import androidx.car.app.OnDoneCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class DeleteTestContext : ContextWrapper(null) {
    override fun getResources(): Resources? = null
    override fun getPackageName(): String = "de.hohlbein.agenteverywhere"
}

class SessionListTemplateTest {
    @Test
    fun buildsOneConversationItemPerSession() {
        val sessions = listOf(
            Session("ses_one", "Nightly run", listOf(Message("assistant", "All done", 1000))),
            Session("ses_two", "Treadmill"),
        )

        val template = buildSessionListTemplate(sessions)
        val items = template.singleList!!.items.filterIsInstance<ConversationItem>()

        assertEquals(listOf("ses_one", "ses_two"), items.map { it.id })
        assertEquals(listOf("Nightly run", "Treadmill"), items.map { it.title.toString() })
    }

    @Test
    fun eachSessionConversationHasADeleteAction() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            context = DeleteTestContext(),
        )
        val item = template.singleList!!.items.filterIsInstance<ConversationItem>().single()

        val action = item.actions.single()
        assertEquals("Remove", action.title.toString())
        assertEquals(R.drawable.ic_delete, action.icon!!.icon!!.resId)
        assertEquals(CarTheme.danger, action.icon!!.tint)
    }

    @Test
    fun deleteConfirmationShowsSessionDeleteAndCancel() {
        val template = buildDeleteConfirmationTemplate(Session("ses_one", "Nightly run"))
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals("Remove from list?", template.header!!.title.toString())
        assertEquals(listOf("Nightly run", "Remove", "Cancel"), titles)
    }

    @Test
    fun deleteConfirmationShowsStatusRows() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val template = buildDeleteConfirmationTemplate(
            session = Session("ses_one", "Nightly run"),
            status = status,
        )
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(
            listOf("Bridge offline", "Nightly run", "Remove", "Cancel"),
            titles,
        )
    }

    @Test
    fun deleteConfirmationSkipsABlankSessionTitleRow() {
        val template = buildDeleteConfirmationTemplate(Session("ses_new", ""))
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(listOf("Remove", "Cancel"), titles)
    }

    @Test
    fun existingListStartsWithNewSessionAndAddExistingRows() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            onCreate = {},
        )
        val items = template.singleList!!.items

        assertEquals("New session", (items[0] as Row).title.toString())
        assertEquals("Add Existing", (items[1] as Row).title.toString())
        assertNotNull(template.singleList!!.onSelectedDelegate)
        assertTrue(items[2] is ConversationItem)
    }

    @Test
    fun manySessionsStayWithinTheHostSixRowLimit() {
        val template = buildSessionListTemplate((1..5).map { Session("ses_$it", "Session $it") })
        val items = template.singleList!!.items
        val rows = items.filterIsInstance<Row>().map { it.title.toString() }
        val conversations = items.filterIsInstance<ConversationItem>()

        assertEquals(SESSION_LIST_MAX_ITEMS, items.size)
        assertEquals(listOf("New session", "Add Existing"), rows.take(2))
        assertEquals(listOf("ses_1", "ses_2", "ses_3"), conversations.map { it.id })
        assertEquals(SESSION_LIST_MORE, (items.last() as Row).title.toString())
    }

    @Test
    fun tappingTheMoreSessionsHintDoesNotOpenAHiddenSession() {
        var opened: String? = null
        val template = buildSessionListTemplate(
            sessions = (1..5).map { Session("ses_$it", "Session $it") },
            onSelected = { opened = it.id },
        )
        val list = template.singleList!!
        val hintIndex = list.items.indexOfLast {
            it is Row && it.title.toString() == SESSION_LIST_MORE
        }
        assertEquals(5, hintIndex)

        list.onSelectedDelegate!!.sendSelected(
            hintIndex,
            object : OnDoneCallback {},
        )

        assertEquals(null, opened)
    }

    @Test
    fun selectionIgnoresIndicesPastTheVisibleSessions() {
        assertEquals(
            SessionSelection.Ignore,
            sessionSelection(5, offlineRowCount = 0, hasErrorRow = false, visibleSessions = 3),
        )
        assertEquals(
            SessionSelection.Open(2),
            sessionSelection(4, offlineRowCount = 0, hasErrorRow = false, visibleSessions = 3),
        )
    }

    @Test
    fun statusRowsLeaveRoomForSessionsWithinTheLimit() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)
        val template = buildSessionListTemplate(
            sessions = (1..3).map { Session("ses_$it", "Session $it") },
            status = status,
        )
        val items = template.singleList!!.items
        val conversations = items.filterIsInstance<ConversationItem>()

        assertEquals(
            listOf("Bridge offline", "VPN offline"),
            items.take(2).map { (it as Row).title.toString() },
        )
        assertEquals(SESSION_LIST_MAX_ITEMS, items.size)
        assertEquals(listOf("ses_1"), conversations.map { it.id })
        assertEquals(SESSION_LIST_MORE, (items.last() as Row).title.toString())
    }

    @Test
    fun blankCreatedTitleStaysBlank() {
        val template = buildSessionListTemplate(listOf(Session("ses_new", "")))
        val item = template.singleList!!.items.filterIsInstance<ConversationItem>().single()

        assertEquals("", item.title.toString())
    }

    @Test
    fun emptyListOffersNewSessionAndAddExistingRows() {
        val empty = buildSessionListTemplate(emptyList())
        val titles = empty.singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("New session", "Add Existing"), titles)
        assertNotNull(empty.singleList!!.onSelectedDelegate)
    }

    @Test
    fun creationErrorIsARowAndKeepsTheListUsable() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            createError = "model unavailable",
        )
        val items = template.singleList!!.items
        val rows = items.filterIsInstance<Row>()

        assertEquals(
            listOf("model unavailable", "New session", "Add Existing"),
            rows.map { it.title.toString() },
        )
        assertEquals(1, items.count { it is ConversationItem })
    }

    @Test
    fun emptyListCreationErrorShowsTheErrorAndNewSessionRow() {
        val template = buildSessionListTemplate(
            sessions = emptyList(),
            createError = "model unavailable",
        )
        val rows = template.singleList!!.items.map { it as Row }

        assertEquals(
            listOf("model unavailable", "New session", "Add Existing"),
            rows.map { it.title.toString() },
        )
    }

    @Test
    fun selectionIndexMapsStatusErrorNewSessionAddExistingAndSessions() {
        assertEquals(SessionSelection.Create, sessionSelection(0, offlineRowCount = 0, hasErrorRow = false))
        assertEquals(SessionSelection.AddExisting, sessionSelection(1, offlineRowCount = 0, hasErrorRow = false))
        assertEquals(SessionSelection.Open(0), sessionSelection(2, offlineRowCount = 0, hasErrorRow = false))
        assertEquals(SessionSelection.Open(1), sessionSelection(3, offlineRowCount = 0, hasErrorRow = false))

        assertEquals(SessionSelection.Ignore, sessionSelection(0, offlineRowCount = 1, hasErrorRow = false))
        assertEquals(SessionSelection.Create, sessionSelection(1, offlineRowCount = 1, hasErrorRow = false))
        assertEquals(SessionSelection.AddExisting, sessionSelection(2, offlineRowCount = 1, hasErrorRow = false))
        assertEquals(SessionSelection.Open(0), sessionSelection(3, offlineRowCount = 1, hasErrorRow = false))

        assertEquals(SessionSelection.Ignore, sessionSelection(0, offlineRowCount = 1, hasErrorRow = true))
        assertEquals(SessionSelection.Ignore, sessionSelection(1, offlineRowCount = 1, hasErrorRow = true))
        assertEquals(SessionSelection.Create, sessionSelection(2, offlineRowCount = 1, hasErrorRow = true))
        assertEquals(SessionSelection.AddExisting, sessionSelection(3, offlineRowCount = 1, hasErrorRow = true))
        assertEquals(SessionSelection.Open(0), sessionSelection(4, offlineRowCount = 1, hasErrorRow = true))
        assertEquals(SessionSelection.Open(1), sessionSelection(5, offlineRowCount = 1, hasErrorRow = true))

        assertEquals(SessionSelection.Ignore, sessionSelection(0, offlineRowCount = 0, hasErrorRow = true))
        assertEquals(SessionSelection.Create, sessionSelection(1, offlineRowCount = 0, hasErrorRow = true))
        assertEquals(SessionSelection.AddExisting, sessionSelection(2, offlineRowCount = 0, hasErrorRow = true))
        assertEquals(SessionSelection.Open(0), sessionSelection(3, offlineRowCount = 0, hasErrorRow = true))
        assertEquals(SessionSelection.Ignore, sessionSelection(-1, offlineRowCount = 0, hasErrorRow = false))

        assertEquals(
            SessionSelection.Ignore,
            sessionSelection(0, offlineRowCount = 0, hasErrorRow = false, hasLoadErrorRow = true),
        )
        assertEquals(
            SessionSelection.Retry,
            sessionSelection(1, offlineRowCount = 0, hasErrorRow = false, hasLoadErrorRow = true),
        )
        assertEquals(
            SessionSelection.Create,
            sessionSelection(2, offlineRowCount = 0, hasErrorRow = false, hasLoadErrorRow = true),
        )
        assertEquals(
            SessionSelection.AddExisting,
            sessionSelection(3, offlineRowCount = 0, hasErrorRow = false, hasLoadErrorRow = true),
        )
        assertEquals(
            SessionSelection.Open(0),
            sessionSelection(4, offlineRowCount = 0, hasErrorRow = false, hasLoadErrorRow = true),
        )
    }

    @Test
    fun creationErrorRowSitsAboveTheNewSessionRow() {
        val template = buildSessionListTemplate(
            sessions = emptyList(),
            status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true),
            createError = "model unavailable",
        )
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(
            listOf("Bridge offline", "model unavailable", "New session", "Add Existing"),
            titles,
        )
    }

    @Test
    fun creatingShowsTheLoadingState() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            creating = true,
        )

        assertTrue(template.isLoading)
    }

    @Test
    fun failedFirstLoadShowsErrorAndRetryInsteadOfTheSpinner() {
        val state = PhoneSessionsState().startLoad()
            .loadFailed("model unavailable", unreachable = false)

        val template = buildSessionListTemplate(
            sessions = state.sessions.orEmpty(),
            loading = state.sessions == null,
            error = state.loadError,
        )
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertFalse(template.isLoading)
        assertEquals(listOf("model unavailable", "Retry"), titles)
    }

    @Test
    fun reachableHttpErrorKeepsAFailureRowAndOffersRetry() {
        val failed = buildSessionListTemplate(emptyList(), error = "model unavailable")
        val titles = failed.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(listOf("model unavailable", "Retry"), titles)
    }

    @Test
    fun reloadErrorKeepsTheListAndAddsARetryRow() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            error = "model unavailable",
        )
        val items = template.singleList!!.items
        val rowTitles = items.filterIsInstance<Row>().map { it.title.toString() }

        assertEquals(
            listOf("model unavailable", "Retry", "New session", "Add Existing"),
            rowTitles,
        )
        assertEquals(1, items.count { it is ConversationItem })
    }

    @Test
    fun offlineBridgeDisablesAddExistingButKeepsNewSessionUsable() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            status = status,
        )
        val rows = template.singleList!!.items.filterIsInstance<Row>()
        val byTitle = rows.associateBy { it.title.toString() }

        assertTrue(byTitle.getValue("New session").isEnabled)
        assertFalse(byTitle.getValue("Add Existing").isEnabled)
    }

    @Test
    fun notificationHintIsARowAndKeepsTheSelectionIndices() {
        val template = buildSessionListTemplate(
            sessions = listOf(Session("ses_one", "Nightly run")),
            notificationsEnabled = false,
        )
        val items = template.singleList!!.items

        assertEquals(NOTIFICATION_HINT, (items[0] as Row).title.toString())
        assertEquals(
            SessionSelection.Ignore,
            sessionSelection(0, offlineRowCount = 0, hasErrorRow = false, hintRowCount = 1),
        )
        assertEquals(
            SessionSelection.Create,
            sessionSelection(1, offlineRowCount = 0, hasErrorRow = false, hintRowCount = 1),
        )
        assertEquals(
            SessionSelection.AddExisting,
            sessionSelection(2, offlineRowCount = 0, hasErrorRow = false, hintRowCount = 1),
        )
        assertEquals(
            SessionSelection.Open(0),
            sessionSelection(3, offlineRowCount = 0, hasErrorRow = false, hintRowCount = 1),
        )
    }

    @Test
    fun emptyListWithNotificationsOffStillOffersNewSession() {
        val template = buildSessionListTemplate(emptyList(), notificationsEnabled = false)
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(listOf(NOTIFICATION_HINT, "New session", "Add Existing"), titles)
    }

    @Test
    fun offlineBridgeReplacesTheErrorRowWithTheStatus() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val failed = buildSessionListTemplate(emptyList(), status = status)
        val titles = failed.singleList!!.items.map { (it as Row).title.toString() }

        val unreachable = buildSessionListTemplate(
            emptyList(),
            error = "Could not load sessions",
            status = status,
        )
        val withError = unreachable.singleList!!.items.map { (it as Row).title.toString() }
        assertFalse(titles.contains("Could not reach the bridge"))
        assertEquals(listOf("Bridge offline"), titles)
        assertEquals(listOf("Bridge offline"), withError)
    }
}
