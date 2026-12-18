package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class SessionKindTest {
    @Test
    fun mapsTheFourWireValues() {
        assertEquals(SessionKind.GENERAL, SessionKind.fromWire("general"))
        assertEquals(SessionKind.DECISION, SessionKind.fromWire("decision"))
        assertEquals(SessionKind.WORK, SessionKind.fromWire("work"))
        assertEquals(SessionKind.FACTORY, SessionKind.fromWire("factory"))
    }

    @Test
    fun unknownOrMissingFallsBackToGeneral() {
        assertEquals(SessionKind.GENERAL, SessionKind.fromWire(null))
        assertEquals(SessionKind.GENERAL, SessionKind.fromWire(""))
        assertEquals(SessionKind.GENERAL, SessionKind.fromWire("something-else"))
    }

    @Test
    fun sessionDefaultsToGeneral() {
        assertEquals(SessionKind.GENERAL, Session("ses_one", "Nightly run").kind)
    }
}
