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
import org.junit.Assert.assertNull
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
    fun tappingTheMoreSessionsHintAdvancesInsteadOfOpeningAHiddenSession() {
        var opened: String? = null
        var more = 0
        val template = buildSessionListTemplate(
            sessions = (1..5).map { Session("ses_$it", "Session $it") },
            onSelected = { opened = it.id },
            onMore = { more++ },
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
        assertEquals(1, more)
    }

    @Test
    fun moreRowPagesThroughRemainingSessionsWithinTheHostLimit() {
        val sessions = (1..7).map { Session("ses_$it", "Session $it") }
        var opened: String? = null
        var more = 0
        val first = buildSessionListTemplate(
            sessions = sessions,
            onSelected = { opened = it.id },
            onMore = { more++ },
        )
        val firstItems = first.singleList!!.items
        val firstCards = firstItems.filterIsInstance<ConversationItem>()

        assertEquals(SESSION_LIST_MAX_ITEMS, firstItems.size)
        assertEquals(listOf("ses_1", "ses_2", "ses_3"), firstCards.map { it.id })
        assertTrue(firstItems.any { it is Row && it.title.toString() == SESSION_LIST_MORE })

        val moreIndex = firstItems.indexOfLast {
            it is Row && it.title.toString() == SESSION_LIST_MORE
        }
        first.singleList!!.onSelectedDelegate!!.sendSelected(moreIndex, object : OnDoneCallback {})
        assertEquals(1, more)
        assertNull(opened)

        val second = buildSessionListTemplate(
            sessions = sessions,
            onSelected = { opened = it.id },
            page = 1,
        )
        val secondItems = second.singleList!!.items
        val secondCards = secondItems.filterIsInstance<ConversationItem>()

        assertEquals(SESSION_LIST_MAX_ITEMS, secondItems.size)
        assertEquals(
            listOf("ses_4", "ses_5", "ses_6", "ses_7"),
            secondCards.map { it.id },
        )
        assertFalse(secondItems.any { it is Row && it.title.toString() == SESSION_LIST_MORE })

        second.singleList!!.onSelectedDelegate!!.sendSelected(2, object : OnDoneCallback {})
        assertEquals("ses_4", opened)
    }

    @Test
    fun sessionPagingIsBoundedWithinTheTemplateQuota() {
        val sessions = (1..20).map { Session("ses_$it", "Session $it") }

        val first = sessionListPage(sessions, capacity = 4, page = 0)
        assertEquals(listOf("ses_1", "ses_2", "ses_3"), first.sessions.map { it.id })
        assertTrue(first.hasMore)
        assertEquals(0, first.hidden)
        assertEquals(0, first.pageIndex)
        assertEquals(SESSION_LIST_MAX_PAGES, first.pageCount)

        val last = sessionListPage(sessions, capacity = 4, page = 99)
        assertEquals(listOf("ses_7", "ses_8", "ses_9"), last.sessions.map { it.id })
        assertFalse(last.hasMore)
        assertEquals(11, last.hidden)
        assertEquals(SESSION_LIST_MAX_PAGES - 1, last.pageIndex)

        val single = sessionListPage(
            listOf(Session("ses_a", "A"), Session("ses_b", "B")),
            capacity = 1,
        )
        assertTrue(single.sessions.isEmpty())
        assertFalse(single.hasMore)
        assertEquals(2, single.hidden)
    }

    @Test
    fun boundedPagesOfferSearchForTheHiddenSessions() {
        val sessions = (1..11).map { Session("ses_$it", "Session $it") }
        var searched = 0

        val template = buildSessionListTemplate(
            sessions = sessions,
            page = 2,
            onSearchLocal = { searched++ },
        )
        val items = template.singleList!!.items
        val cards = items.filterIsInstance<ConversationItem>()
        val searchTitle = sessionListHiddenMoreTitle(2)

        assertEquals(listOf("ses_7", "ses_8", "ses_9"), cards.map { it.id })
        assertEquals(searchTitle, (items.last() as Row).title.toString())
        assertEquals(SESSION_LIST_MAX_ITEMS, items.size)
        assertEquals(
            SessionSelection.Search,
            sessionSelection(
                index = 5,
                offlineRowCount = 0,
                hasErrorRow = false,
                visibleSessions = 3,
                hasSearchRow = true,
            ),
        )

        template.singleList!!.onSelectedDelegate!!.sendSelected(
            items.lastIndex,
            object : OnDoneCallback {},
        )
        assertEquals(1, searched)
    }

    @Test
    fun offlineStatusRowsKeepSevenSessionsReachableThroughTheSearchRow() {
        val sessions = (1..7).map { Session("ses_$it", "Session $it") }
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = false)
        var searched = 0
        val template = buildSessionListTemplate(
            sessions = sessions,
            status = status,
            page = 2,
            onSearchLocal = { searched++ },
        )
        val items = template.singleList!!.items
        val rows = items.filterIsInstance<Row>().map { it.title.toString() }
        val cards = items.filterIsInstance<ConversationItem>()

        assertEquals(SESSION_LIST_MAX_ITEMS, items.size)
        assertEquals(listOf("ses_3"), cards.map { it.id })
        assertEquals(sessionListHiddenMoreTitle(4), rows.last())

        template.singleList!!.onSelectedDelegate!!.sendSelected(
            items.lastIndex,
            object : OnDoneCallback {},
        )
        assertEquals(1, searched)
    }

    @Test
    fun hostListLimitSmallerThanSixShrinksThePageCapacity() {
        assertEquals(4, sessionListRowLimit(4))
        assertEquals(SESSION_LIST_MAX_ITEMS, sessionListRowLimit(0))
        assertEquals(SESSION_LIST_MAX_ITEMS, sessionListRowLimit(500))
        assertEquals(SESSION_LIST_MAX_ITEMS, sessionListRowLimit(1000))

        val template = buildSessionListTemplate(
            sessions = (1..7).map { Session("ses_$it", "Session $it") },
            listLimit = 4,
        )
        val items = template.singleList!!.items
        assertEquals(4, items.size)
        assertEquals(
            listOf("ses_1"),
            items.filterIsInstance<ConversationItem>().map { it.id },
        )
        assertEquals(SESSION_LIST_MORE, (items.last() as Row).title.toString())
    }

    @Test
    fun largeHostContentLimitStillPagesAtSixRows() {
        // The Android Auto DHU reports a 1000-item list limit; paging must still work.
        val template = buildSessionListTemplate(
            sessions = (1..20).map { Session("ses_$it", "Session $it") },
            listLimit = 1000,
        )
        val items = template.singleList!!.items

        assertEquals(SESSION_LIST_MAX_ITEMS, items.size)
        assertEquals(
            listOf("ses_1", "ses_2", "ses_3"),
            items.filterIsInstance<ConversationItem>().map { it.id },
        )
        assertEquals(SESSION_LIST_MORE, (items.last() as Row).title.toString())
    }

    @Test
    fun sessionSelectionResolvesTheMoreRowAfterVisibleSessions() {
        assertEquals(
            SessionSelection.More,
            sessionSelection(
                index = 5,
                offlineRowCount = 0,
                hasErrorRow = false,
                visibleSessions = 3,
                hasMoreRow = true,
            ),
        )
        assertEquals(
            SessionSelection.Ignore,
            sessionSelection(
                index = 5,
                offlineRowCount = 0,
                hasErrorRow = false,
                visibleSessions = 3,
            ),
        )
        assertEquals(
            SessionSelection.More,
            sessionSelection(
                index = 6,
                offlineRowCount = 1,
                hasErrorRow = false,
                visibleSessions = 3,
                hasMoreRow = true,
            ),
        )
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
