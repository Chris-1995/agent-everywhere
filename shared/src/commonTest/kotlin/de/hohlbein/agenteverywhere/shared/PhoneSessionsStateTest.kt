package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneSessionsStateTest {
    private val existing = Session("ses_one", "Nightly run")

    @Test
    fun emptyLoadIsReadyWithoutAutoCreating() {
        val state = PhoneSessionsState().loaded(emptyList())

        assertEquals(emptyList<Session>(), state.sessions)
        assertTrue(state.loaded)
        assertFalse(state.loading)
        assertNull(state.createError)
        assertEquals(emptyList<Session>(), state.loadFailed("Bridge down", unreachable = true).sessions)
    }

    @Test
    fun existingSessionsStayAndDoNotCreate() {
        val state = PhoneSessionsState().loaded(listOf(existing))

        assertTrue(state.loaded)
        assertEquals("Nightly run", state.sessions!!.single().title)
    }

    @Test
    fun failedReloadOfAnEmptyListShowsTheErrorInsteadOfCreating() {
        val loading = PhoneSessionsState().loaded(emptyList()).startLoad()
        assertTrue(loading.loading)

        val failed = loading.loadFailed("HTTP 500")

        assertEquals(emptyList(), failed.sessions)
        assertEquals("HTTP 500", failed.loadError)
        assertFalse(failed.loading)
        assertFalse(failed.unreachable)
    }

    @Test
    fun unreachableReloadOfAnEmptyListKeepsTheEmptyList() {
        val failed = PhoneSessionsState().loaded(emptyList())
            .startLoad()
            .loadFailed("Bridge down", unreachable = true)

        assertEquals(emptyList(), failed.sessions)
        assertNull(failed.loadError)
        assertTrue(failed.unreachable)
    }

    @Test
    fun failedFirstLoadKeepsTheKnownEmptyLocalList() {
        val state = PhoneSessionsState().startLoad().loadFailed("Bridge offline")

        assertEquals("Bridge offline", state.loadError)
        assertEquals(emptyList<Session>(), state.sessions)
        assertFalse(state.loaded)
    }

    @Test
    fun offlineLoadFillsCachedLocalSessions() {
        val cached = listOf(
            Session(
                "ses_one",
                "Nightly run",
                listOf(Message("assistant", "Last answer", 7)),
            ),
        )

        val failed = PhoneSessionsState().startLoad().loadFailed(
            "Bridge down",
            unreachable = true,
            cached = cached,
        )

        assertEquals(cached, failed.sessions)
        assertTrue(failed.unreachable)
        assertFalse(failed.loaded)
        assertNull(failed.loadError)
    }

    @Test
    fun transportFailureHasNoErrorRowAndRetriesOnVpnReconnect() {
        val failed = PhoneSessionsState().startLoad()
            .loadFailed("Bridge down", unreachable = true)

        assertNull(failed.loadError)
        assertTrue(failed.unreachable)
        assertFalse(failed.loaded)
        assertTrue(shouldReloadOnVpnReconnect(true, failed.loaded, failed.unreachable))

        val loaded = failed.loaded(listOf(existing))
        assertFalse(loaded.unreachable)
        assertTrue(loaded.loaded)
        assertFalse(shouldReloadOnVpnReconnect(true, loaded.loaded, loaded.unreachable))
    }

    @Test
    fun retryAfterUnreachableFailureShowsChecking() {
        val failed = PhoneSessionsState().startLoad()
            .loadFailed("Bridge down", unreachable = true)

        val retried = failed.startLoad()

        assertFalse(retried.unreachable)
        assertTrue(retried.loading)
        assertEquals(
            BridgeStatus.CHECKING,
            bridgeStatus(checking = retried.loading, unreachable = retried.unreachable),
        )
    }

    @Test
    fun unreachableCreateFailureKeepsTheListLoadedForAReload() {
        val failed = PhoneSessionsState().loaded(listOf(existing))
            .startCreate()
            .createFailed("Bridge down", unreachable = true)

        assertTrue(failed.unreachable)
        assertTrue(failed.loaded)
        assertEquals("Bridge down", failed.createError)
        assertTrue(shouldReloadOnVpnReconnect(true, failed.loaded, failed.unreachable))
    }

    @Test
    fun failedReloadKeepsSessionsAndShowsTheError() {
        val failed = PhoneSessionsState().loaded(listOf(existing))
            .startLoad()
            .loadFailed("HTTP 500")

        assertEquals(listOf(existing), failed.sessions)
        assertEquals("HTTP 500", failed.loadError)
        assertFalse(failed.unreachable)
        assertFalse(failed.loading)
    }

    @Test
    fun unreachableReloadKeepsSessionsWithoutAnErrorRow() {
        val failed = PhoneSessionsState().loaded(listOf(existing))
            .startLoad()
            .loadFailed("Bridge down", unreachable = true)

        assertEquals(listOf(existing), failed.sessions)
        assertNull(failed.loadError)
        assertTrue(failed.unreachable)
        assertFalse(failed.loading)
    }

    @Test
    fun httpLoadFailureKeepsTheErrorRowAndBridgeReachable() {
        val failed = PhoneSessionsState().startLoad().loadFailed("model unavailable")

        assertEquals("model unavailable", failed.loadError)
        assertFalse(failed.unreachable)
        assertFalse(failed.loaded)
        assertTrue(shouldReloadOnVpnReconnect(true, failed.loaded, failed.unreachable))
    }

    @Test
    fun startingCreateStopsTheDirectTrigger() {
        val state = PhoneSessionsState().loaded(emptyList()).startCreate()

        assertTrue(state.creating)
    }

    @Test
    fun creationFailureKeepsTheErrorAndRetryStartsAgain() {
        val failed = PhoneSessionsState().loaded(emptyList())
            .startCreate()
            .createFailed("model unavailable")

        assertFalse(failed.creating)
        assertEquals("model unavailable", failed.createError)

        val retried = failed.startCreate()
        assertTrue(retried.creating)
        assertNull(retried.createError)
    }

    @Test
    fun createdSessionIsAdded() {
        val state = PhoneSessionsState().loaded(listOf(existing))
            .startCreate()
            .created(Session("ses_new", ""))

        assertEquals(listOf("ses_one", "ses_new"), state.sessions!!.map { it.id })
        assertEquals("", state.sessions!!.last().title)
        assertFalse(state.creating)
        assertNull(state.createError)
    }

    @Test
    fun createdSessionAddsToEmptyListAndDoesNotDuplicate() {
        val created = PhoneSessionsState().loaded(emptyList())
            .startCreate()
            .created(Session("ses_new", ""))
        assertEquals(listOf("ses_new"), created.sessions!!.map { it.id })

        val again = created.loaded(listOf(Session("ses_new", "Named"))).created(Session("ses_new", ""))

        assertEquals(1, again.sessions!!.count { it.id == "ses_new" })
        assertEquals("Named", again.sessions!!.single().title)
    }

    @Test
    fun openedSessionIsAddedToTheLocalListAutomatically() {
        val opened = PhoneSessionsState().loaded(emptyList())
            .withSession(Session("ses_added", "Existing chat"))

        assertEquals(listOf("ses_added"), opened.sessions!!.map { it.id })
        assertEquals("Existing chat", opened.sessions!!.single().title)
        assertTrue(opened.loaded)
        assertFalse(opened.loading)
    }

    @Test
    fun openingAnExistingSessionKeepsItsPreviewAndUpdatesMetadata() {
        val preview = Message("assistant", "Latest answer", 2)
        val state = PhoneSessionsState().loaded(listOf(existing.copy(messages = listOf(preview))))
            .withSession(Session("ses_one", "Renamed"))

        val session = state.sessions!!.single()
        assertEquals("Renamed", session.title)
        assertEquals(listOf(preview), session.messages)
    }

    @Test
    fun openingWithoutPageKeepsTheCachedPage() {
        val cached = Session("ses_one", "Nightly run", page = "https://example.test/page")
        val state = PhoneSessionsState().loaded(listOf(cached))
            .withSession(Session("ses_one", "Nightly run"))

        assertEquals("https://example.test/page", state.sessions!!.single().page)
    }

    @Test
    fun loadedListKeepsTheOpencodeTitleAndBlankTitleStaysEmpty() {
        val state = PhoneSessionsState().loaded(
            listOf(
                Session("ses_one", "Treadmill question"),
                Session("ses_blank", ""),
            ),
        )

        assertEquals("Treadmill question", state.find("ses_one")!!.title)
        assertEquals("", state.find("ses_blank")!!.title)
        assertFalse(state.sessions!!.any { it.title == "Voice session" })
        assertFalse(state.sessions!!.any { it.title == "(untitled)" })
    }

    @Test
    fun loadedSessionsKeepKindOrderAndMessages() {
        val decision = Session(
            "ses_decision",
            "Pick a direction",
            messages = listOf(
                Message("user", "Which one?", 1),
                Message("assistant", "Last night works", 2),
            ),
            kind = SessionKind.DECISION,
        )
        val work = Session("ses_work", "Work", kind = SessionKind.WORK)

        val state = PhoneSessionsState().loaded(listOf(decision, work))

        assertEquals(listOf("ses_decision", "ses_work"), state.sessions!!.map { it.id })
        assertEquals(SessionKind.DECISION, state.sessions!!.first().kind)
        assertEquals(SessionKind.WORK, state.sessions!!.last().kind)
        assertEquals(
            "Last night works",
            markdownInlineText(latestMessagePreviewInlines(decision.messages)!!),
        )
        assertNull(latestMessagePreviewInlines(work.messages))
    }

    @Test
    fun previewsLoadedFillsMatchingSessionPreviewsOnly() {
        val other = Session("ses_two", "Park")
        val loaded = PhoneSessionsState().loaded(listOf(existing, other))
        val messages = listOf(Message("assistant", "Latest answer", 2))

        val updated = loaded.previewsLoaded(
            listOf(
                existing.copy(title = "Renamed", messages = messages),
                other.copy(messages = emptyList()),
            ),
        )

        assertEquals(messages, updated.sessions!!.first().messages)
        assertEquals("Renamed", updated.sessions!!.first().title)
        assertEquals(emptyList(), updated.sessions!!.last().messages)
        assertEquals(loaded, loaded.previewsLoaded(emptyList()))
    }

    @Test
    fun previewsLoadedKeepsTreeFieldsFromThePreview() {
        val loaded = PhoneSessionsState().loaded(listOf(existing))
        val preview = existing.copy(
            parentId = "ses_parent",
            agent = "factory",
            status = "running",
            childrenRunning = 3,
            childrenCount = 4,
        )

        val updated = loaded.previewsLoaded(listOf(preview))

        val session = updated.sessions!!.single()
        assertEquals("ses_parent", session.parentId)
        assertEquals("factory", session.agent)
        assertEquals("running", session.status)
        assertEquals(3, session.childrenRunning)
        assertEquals(4, session.childrenCount)
    }

    @Test
    fun previewsLoadedKeepsTheCachedTitleWhenThePreviewTitleIsBlank() {
        val loaded = PhoneSessionsState().loaded(listOf(existing))

        val updated = loaded.previewsLoaded(listOf(existing.copy(title = "")))

        assertEquals("Nightly run", updated.sessions!!.single().title)
    }

    @Test
    fun previewsLoadedDoesNotDropASessionCreatedAfterTheRequest() {
        val message = Message("assistant", "Latest answer", 2)
        val loaded = PhoneSessionsState().loaded(listOf(existing))
            .startCreate()
            .created(Session("ses_new", ""))

        val updated = loaded.previewsLoaded(listOf(existing.copy(messages = listOf(message))))

        assertEquals(listOf("ses_one", "ses_new"), updated.sessions!!.map { it.id })
        assertEquals(listOf(message), updated.find("ses_one")!!.messages)
    }

    @Test
    fun reloadKeepsThePreviousPreviewUntilTheNewOneArrives() {
        val message = Message("assistant", "Latest answer", 2)
        val loaded = PhoneSessionsState().loaded(listOf(existing))
            .previewsLoaded(listOf(existing.copy(messages = listOf(message))))

        val reloaded = loaded.loaded(listOf(existing))

        assertEquals(listOf(message), reloaded.find("ses_one")!!.messages)
    }

    @Test
    fun deleteWaitsForConfirmationAndCanBeCancelled() {
        val loaded = PhoneSessionsState().loaded(listOf(existing))

        val requested = loaded.requestDelete("ses_one")
        assertEquals("ses_one", requested.pendingDeleteId)
        assertEquals(listOf("ses_one"), requested.sessions!!.map { it.id })

        val cancelled = requested.cancelDelete()
        assertNull(cancelled.pendingDeleteId)
    }

    @Test
    fun deletedSessionIsRemovedFromTheLocalList() {
        val state = PhoneSessionsState().loaded(listOf(existing, Session("ses_two", "Park")))
            .requestDelete("ses_one")
            .deleted("ses_one")

        assertEquals(listOf("ses_two"), state.sessions!!.map { it.id })
        assertNull(state.pendingDeleteId)
        assertTrue(state.loaded)
    }

    @Test
    fun deletingTheOnlySessionLeavesAnEmptyLoadedList() {
        val deleted = PhoneSessionsState().loaded(listOf(existing))
            .requestDelete("ses_one")
            .deleted("ses_one")

        assertEquals(emptyList<Session>(), deleted.sessions)
        assertTrue(deleted.loaded)
    }

    @Test
    fun previewTakesTheNewestNonBlankMessage() {
        val messages = listOf(
            Message("user", "First", 1),
            Message("assistant", "Latest answer", 2),
            Message("user", "   ", 3),
        )

        assertEquals("Latest answer", markdownInlineText(latestMessagePreviewInlines(messages)!!))
        assertNull(latestMessagePreviewInlines(emptyList()))
    }

    @Test
    fun previewInlinesKeepMarkdownFormatting() {
        val messages = listOf(
            Message(
                "assistant",
                "Merged [PR #65](https://example.test/pull/65)\ninto **`main`**",
                1,
            ),
        )

        val inlines = latestMessagePreviewInlines(messages)!!

        assertEquals("Merged PR #65 into main", markdownInlineText(inlines))
        assertTrue(inlines.any { it is MarkdownInline.Link })
        assertTrue(inlines.any { it is MarkdownInline.Text && it.bold && it.code })
    }
}
