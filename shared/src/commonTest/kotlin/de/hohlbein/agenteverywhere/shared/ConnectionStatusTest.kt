package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionStatusTest {
    @Test
    fun connectedShowsNoLabels() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = true)

        assertNull(status.bridgeLabel)
        assertNull(status.vpnLabel)
        assertTrue(status.offlineLabels.isEmpty())
        assertFalse(status.bridgePulses)
    }

    @Test
    fun checkingPulsesTheBridgeWithoutALabel() {
        val status = ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true)

        assertTrue(status.bridgePulses)
        assertTrue(status.offlineLabels.isEmpty())
    }

    @Test
    fun bridgeOfflineIsLabelled() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)

        assertEquals("Bridge offline", status.bridgeLabel)
        assertNull(status.vpnLabel)
        assertEquals(listOf("Bridge offline"), status.offlineLabels)
    }

    @Test
    fun missingVpnMakesBothOffline() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)

        assertEquals(BridgeStatus.OFFLINE, status.bridge)
        assertEquals(VpnStatus.OFFLINE, status.vpn)
        assertEquals(listOf("Bridge offline", "VPN offline"), status.offlineLabels)
    }
}
