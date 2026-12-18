package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.iconRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionIconsTest {
    @Test
    fun mapsAllFourKindsToFourDifferentIcons() {
        val icons = SessionKind.entries.map { it.iconRes() }

        assertEquals(4, icons.size)
        assertEquals(4, icons.toSet().size)
        assertTrue(icons.all { it != 0 })
    }

    @Test
    fun unknownKindFallsBackToGeneralIcon() {
        assertEquals(
            SessionKind.GENERAL.iconRes(),
            SessionKind.fromWire("unknown").iconRes(),
        )
    }
}
