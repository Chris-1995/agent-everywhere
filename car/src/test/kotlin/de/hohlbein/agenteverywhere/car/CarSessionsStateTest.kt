package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarSessionsStateTest {
    private val existing = Session("ses_one", "Nightly run")

    @Test
    fun pendingDeleteResolvesTheSessionFromTheSharedState() {
        val state = PhoneSessionsState().loaded(listOf(existing))
            .requestDelete("ses_one")

        assertEquals(existing, CarSessionsState.of(state).pendingDelete)
    }

    @Test
    fun noPendingDeleteLeavesTheConfirmationEmpty() {
        val loaded = PhoneSessionsState().loaded(listOf(existing))

        assertNull(CarSessionsState.of(loaded).pendingDelete)
        val cancelled = loaded.requestDelete("ses_one").cancelDelete()
        assertNull(CarSessionsState.of(cancelled).pendingDelete)
        assertNull(CarSessionsState.of(loaded.deleted("ses_one")).pendingDelete)
    }

    @Test
    fun unknownPendingDeleteHasNoConfirmation() {
        val state = PhoneSessionsState().loaded(emptyList())
            .requestDelete("ses_missing")

        assertNull(CarSessionsState.of(state).pendingDelete)
    }
}
