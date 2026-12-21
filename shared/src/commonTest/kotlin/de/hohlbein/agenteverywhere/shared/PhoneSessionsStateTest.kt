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
        assertEquals("Last night works", latestMessagePreview(decision.messages))
        assertNull(latestMessagePreview(work.messages))
    }

    @Test
    fun previewsLoadedFillsMatchingSessionPreviewsOnly() {
        val other = Session("ses_two", "Park")
        val loaded = PhoneSessionsState().loaded(listOf(existing, other))
        val messages = listOf(Message("assistant", "Latest answer", 2))

        val updated = loaded.previewsLoaded(
            listOf(
                existing.copy(messages = messages),
                other.copy(messages = emptyList()),
            ),
        )

        assertEquals(messages, updated.sessions!!.first().messages)
        assertEquals(emptyList(), updated.sessions!!.last().messages)
        assertEquals(loaded, loaded.previewsLoaded(emptyList()))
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
        assertNull(requested.deletingSessionId)
        assertEquals(listOf("ses_one"), requested.sessions!!.map { it.id })

        val cancelled = requested.cancelDelete()
        assertNull(cancelled.pendingDeleteId)
        assertNull(cancelled.deleteError)

        val deleting = requested.startDelete("ses_one")
        assertNull(deleting.pendingDeleteId)
        assertEquals("ses_one", deleting.deletingSessionId)
        assertFalse(deleting.unreachable)
    }

    @Test
    fun deletedSessionIsRemovedAndClearsDeleting() {
        val state = PhoneSessionsState().loaded(listOf(existing, Session("ses_two", "Park")))
            .requestDelete("ses_one")
            .startDelete("ses_one")
            .deleted("ses_one")

        assertEquals(listOf("ses_two"), state.sessions!!.map { it.id })
        assertNull(state.pendingDeleteId)
        assertNull(state.deletingSessionId)
        assertNull(state.deleteError)
    }

    @Test
    fun deleteFailureKeepsTheListAndShowsTheError() {
        val state = PhoneSessionsState().loaded(listOf(existing))
            .requestDelete("ses_one")
            .startDelete("ses_one")
            .deleteFailed("model unavailable")

        assertEquals(listOf("ses_one"), state.sessions!!.map { it.id })
        assertNull(state.deletingSessionId)
        assertEquals("model unavailable", state.deleteError)
        assertFalse(state.unreachable)

        val unreachable = state.startDelete("ses_one").deleteFailed("timeout", unreachable = true)
        assertTrue(unreachable.unreachable)
        assertNull(unreachable.deleteError)
        assertTrue(shouldReloadOnVpnReconnect(true, unreachable.loaded, unreachable.unreachable))
    }

    @Test
    fun deletingTheOnlySessionReloadsEmptyAndCreatesAgain() {
        val deleted = PhoneSessionsState().loaded(listOf(existing))
            .requestDelete("ses_one")
            .startDelete("ses_one")
            .deleted("ses_one")
        assertEquals(emptyList<Session>(), deleted.sessions)

        val reloaded = deleted.startLoad().loaded(emptyList())

        assertTrue(reloaded.createDirectly)
    }

    @Test
    fun reloadClearsAStaleDeleteError() {
        val failed = PhoneSessionsState().loaded(listOf(existing))
            .requestDelete("ses_one")
            .startDelete("ses_one")
            .deleteFailed("model unavailable")
        assertEquals("model unavailable", failed.deleteError)

        val reloading = failed.startLoad()
        assertNull(reloading.deleteError)

        val reloaded = failed.loaded(listOf(existing))
        assertNull(reloaded.deleteError)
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

    @Test
    fun previewRendersMarkdownAsOnePlainLine() {
        val messages = listOf(
            Message(
                "assistant",
                "Merged [PR #65](https://github.com/Chris-1995/agent-everywhere/pull/65)\n" +
                    "into `main` with `app/src/main/MainActivity.kt`",
                1,
            ),
        )

        assertEquals(
            "Merged PR #65 into main with app/src/main/MainActivity.kt",
            latestMessagePreview(messages),
        )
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
