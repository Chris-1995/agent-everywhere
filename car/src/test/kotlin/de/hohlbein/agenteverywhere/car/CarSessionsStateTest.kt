package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Reply
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class CreateRecordingClient : BridgeClient {
    var title: String? = null
    var channel: String? = null
    var device: String? = null
    var agent: String? = null
    var createdId = "ses_new"
    val deleted = mutableListOf<String>()

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String {
        this.title = title
        this.channel = channel
        this.device = device
        this.agent = agent
        return createdId
    }

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean {
        deleted += sessionId
        return true
    }
}

class CarSessionsStateTest {
    private val existing = Session("ses_one", "Nightly run")

    @Test
    fun createCarSessionUsesTheCarValuesAndKeepsTitleEmpty() {
        val client = CreateRecordingClient()

        val id = createCarSession(client)

        assertEquals("ses_new", id)
        assertEquals("", client.title)
        assertEquals("car", client.channel)
        assertEquals("android-auto", client.device)
        assertEquals("general", client.agent)
    }

    @Test
    fun emptySuccessfulLoadCreatesDirectlyOnce() {
        val state = CarSessionsState().loadStarted().loaded(emptyList())

        assertTrue(state.createDirectly)
        assertFalse(state.loading)
        assertTrue(state.loaded)

        val creating = state.startCreate()
        assertFalse(creating.createDirectly)
        assertTrue(creating.creating)
    }

    @Test
    fun existingListDoesNotCreateDirectly() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))

        assertFalse(state.createDirectly)
        assertEquals("Nightly run", state.sessions!!.single().title)
    }

    @Test
    fun unreachableLoadHasNoErrorRowAndDoesNotCreate() {
        val state = CarSessionsState().loadStarted().loadFailed("timeout", unreachable = true)

        assertTrue(state.unreachable)
        assertNull(state.error)
        assertEquals(emptyList<Session>(), state.sessions)
        assertFalse(state.createDirectly)
    }

    @Test
    fun startingAReloadClearsStaleUnreachable() {
        val failed = CarSessionsState().loadStarted().loadFailed("timeout", unreachable = true)
        assertTrue(failed.unreachable)

        val reloading = failed.loadStarted()

        assertFalse(reloading.unreachable)
        assertTrue(reloading.loading)
    }

    @Test
    fun reachableHttpLoadFailureKeepsItsErrorAndDoesNotCreate() {
        val state = CarSessionsState().loadStarted()
            .loadFailed("model unavailable", unreachable = false)

        assertFalse(state.unreachable)
        assertEquals("model unavailable", state.error)
        assertEquals(emptyList<Session>(), state.sessions)
        assertFalse(state.createDirectly)
    }

    @Test
    fun reloadFailureKeepsTheLoadedList() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .loadStarted()
            .loadFailed("model unavailable", unreachable = false)

        assertEquals(listOf("ses_one"), state.sessions!!.map { it.id })
        assertEquals("model unavailable", state.error)
        assertFalse(state.loading)
    }

    @Test
    fun creationFailureKeepsTheErrorAndAllowsRetry() {
        val failed = CarSessionsState().loadStarted().loaded(listOf(existing))
            .startCreate()
            .createFailed("model unavailable")

        assertFalse(failed.creating)
        assertEquals("model unavailable", failed.createError)
        assertEquals(listOf("ses_one"), failed.sessions!!.map { it.id })
        assertFalse(failed.createDirectly)

        val retried = failed.startCreate()
        assertTrue(retried.creating)
        assertNull(retried.createError)
    }

    @Test
    fun createdSessionIsAddedOnceAndClearsUnreachable() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .startCreate()
            .createFailed("timeout", unreachable = true)
        assertTrue(state.unreachable)

        val retried = state.startCreate()
        assertFalse(retried.unreachable)

        val created = retried.createFailed("timeout", unreachable = true).startCreate()
            .created(Session("ses_new", ""))

        assertEquals(listOf("ses_one", "ses_new"), created.sessions!!.map { it.id })
        assertEquals("", created.sessions!!.last().title)
        assertFalse(created.unreachable)
        assertFalse(created.creating)
        assertNull(created.createError)
        assertFalse(created.createDirectly)
    }

    @Test
    fun createdSessionIsNotDuplicated() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .startCreate()
            .created(Session("ses_one", ""))

        assertEquals(listOf("ses_one"), state.sessions!!.map { it.id })
        assertEquals("Nightly run", state.sessions!!.single().title)
    }

    @Test
    fun createdSessionAddsToAnEmptyList() {
        val state = CarSessionsState().loadStarted().loaded(emptyList())
            .startCreate()
            .created(Session("ses_new", ""))

        assertEquals(listOf("ses_new"), state.sessions!!.map { it.id })
        assertFalse(state.createDirectly)
    }

    @Test
    fun deleteNeedsConfirmationBeforeStarting() {
        val loaded = CarSessionsState().loadStarted().loaded(listOf(existing))

        val requested = loaded.requestDelete(existing)
        assertEquals(existing, requested.pendingDelete)
        assertFalse(requested.deleting)
        assertEquals(listOf("ses_one"), requested.sessions!!.map { it.id })

        val cancelled = requested.cancelDelete()
        assertNull(cancelled.pendingDelete)
        assertNull(cancelled.deleteError)

        val deleting = requested.startDelete()
        assertTrue(deleting.deleting)
        assertEquals(existing, deleting.pendingDelete)
        assertFalse(deleting.unreachable)
    }

    @Test
    fun deletedSessionIsRemovedAndConfirmationClosed() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .requestDelete(existing)
            .startDelete()
            .deleted(existing.id)

        assertEquals(emptyList<Session>(), state.sessions)
        assertNull(state.pendingDelete)
        assertFalse(state.deleting)
        assertNull(state.deleteError)
    }

    @Test
    fun deleteFailureKeepsTheSessionAndShowsTheError() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .requestDelete(existing)
            .startDelete()
            .deleteFailed("model unavailable")

        assertEquals(listOf("ses_one"), state.sessions!!.map { it.id })
        assertEquals(existing, state.pendingDelete)
        assertFalse(state.deleting)
        assertEquals("model unavailable", state.deleteError)
        assertFalse(state.unreachable)

        val unreachable = state.startDelete().deleteFailed("timeout", unreachable = true)
        assertTrue(unreachable.unreachable)
        assertNull(unreachable.deleteError)
    }

    @Test
    fun deletingTheOnlySessionLetsAnEmptyReloadCreateAgain() {
        val state = CarSessionsState().loadStarted().loaded(listOf(existing))
            .requestDelete(existing)
            .startDelete()
            .deleted(existing.id)
            .loadStarted()
            .loaded(emptyList())

        assertTrue(state.createDirectly)
    }

    @Test
    fun reloadClearsAStaleDeleteError() {
        val failed = CarSessionsState().loadStarted().loaded(listOf(existing))
            .requestDelete(existing)
            .startDelete()
            .deleteFailed("model unavailable")
        assertEquals("model unavailable", failed.deleteError)

        val reloading = failed.loadStarted()
        assertNull(reloading.deleteError)

        val reloaded = failed.loaded(listOf(existing))
        assertNull(reloaded.deleteError)
    }
}
