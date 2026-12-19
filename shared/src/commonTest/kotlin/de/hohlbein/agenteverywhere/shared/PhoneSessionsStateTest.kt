package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneSessionsStateTest {
    private val existing = Session("ses_one", "Nightly run")

    @Test
    fun emptyLoadCreatesDirectly() {
        val state = PhoneSessionsState().loaded(emptyList())

        assertTrue(state.createDirectly)
        assertFalse(state.hasNewSessionRow)
        assertFalse(state.loading)
    }

    @Test
    fun existingSessionsShowTheNewSessionRowAndDoNotCreate() {
        val state = PhoneSessionsState().loaded(listOf(existing))

        assertFalse(state.createDirectly)
        assertTrue(state.hasNewSessionRow)
        assertEquals("Nightly run", state.sessions!!.single().title)
    }

    @Test
    fun failedReloadOfAnEmptyListShowsTheErrorInsteadOfCreating() {
        val loading = PhoneSessionsState().loaded(emptyList()).startLoad()
        assertTrue(loading.loading)
        assertFalse(loading.createDirectly)

        val failed = loading.loadFailed("HTTP 500")

        assertEquals(emptyList(), failed.sessions)
        assertEquals("HTTP 500", failed.loadError)
        assertFalse(failed.loading)
        assertFalse(failed.unreachable)
        assertFalse(failed.createDirectly)
    }

    @Test
    fun unreachableReloadOfAnEmptyListDoesNotCreateDirectly() {
        val failed = PhoneSessionsState().loaded(emptyList())
            .startLoad()
            .loadFailed("Bridge down", unreachable = true)

        assertEquals(emptyList(), failed.sessions)
        assertNull(failed.loadError)
        assertTrue(failed.unreachable)
        assertFalse(failed.createDirectly)
    }

    @Test
    fun failedLoadDoesNotCreateDirectly() {
        val state = PhoneSessionsState().startLoad().loadFailed("Bridge offline")

        assertFalse(state.createDirectly)
        assertEquals("Bridge offline", state.loadError)
        assertNull(state.sessions)
    }

    @Test
    fun transportFailureHasNoErrorRowAndRetriesOnVpnReconnect() {
        val failed = PhoneSessionsState().startLoad()
            .loadFailed("Bridge down", unreachable = true)

        assertNull(failed.loadError)
        assertTrue(failed.unreachable)
        assertFalse(failed.loaded)
        assertFalse(failed.createDirectly)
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
        assertFalse(failed.createDirectly)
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
        assertFalse(failed.createDirectly)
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
        assertFalse(state.createDirectly)
    }

    @Test
    fun creationFailureKeepsTheErrorAndRetryStartsAgain() {
        val failed = PhoneSessionsState().loaded(emptyList())
            .startCreate()
            .createFailed("model unavailable")

        assertFalse(failed.creating)
        assertFalse(failed.createDirectly)
        assertEquals("model unavailable", failed.createError)

        val retried = failed.startCreate()
        assertTrue(retried.creating)
        assertNull(retried.createError)
        assertFalse(retried.createDirectly)
    }

    @Test
    fun createdSessionIsAddedAndOpened() {
        val state = PhoneSessionsState().loaded(listOf(existing))
            .startCreate()
            .created(Session("ses_new", ""))

        assertEquals(listOf("ses_one", "ses_new"), state.sessions!!.map { it.id })
        assertEquals("", state.sessions!!.last().title)
        assertEquals("ses_new", state.openedSessionId)
        assertFalse(state.creating)
        assertNull(state.createError)
        assertTrue(state.hasNewSessionRow)

        val handled = state.openedSessionHandled()
        assertNull(handled.openedSessionId)
        assertEquals(listOf("ses_one", "ses_new"), handled.sessions!!.map { it.id })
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
    fun loadedListKeepsTheOpencodeTitle() {
        val state = PhoneSessionsState().loaded(listOf(Session("ses_one", "Treadmill question")))

        assertEquals("Treadmill question", state.find("ses_one")!!.title)
        assertFalse(state.sessions!!.any { it.title == "Voice session" })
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
        assertEquals("Last night works", latestMessagePreview(decision.messages))
        assertNull(latestMessagePreview(work.messages))
    }

    @Test
    fun previewTakesTheNewestNonBlankMessage() {
        val messages = listOf(
            Message("user", "First", 1),
            Message("assistant", "Latest answer", 2),
            Message("user", "   ", 3),
        )

        assertEquals("Latest answer", latestMessagePreview(messages))
        assertNull(latestMessagePreview(emptyList()))
    }
}
