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

    @Test
    fun bridgeStatusMapsUnreachableCheckingAndConnected() {
        assertEquals(BridgeStatus.OFFLINE, bridgeStatus(checking = true, unreachable = true))
        assertEquals(BridgeStatus.CHECKING, bridgeStatus(checking = true, unreachable = false))
        assertEquals(BridgeStatus.CONNECTED, bridgeStatus(checking = false, unreachable = false))
        assertEquals(BridgeStatus.OFFLINE, bridgeStatus(checking = false, unreachable = true))
    }

    @Test
    fun offlineIsTrueForBridgeOrVpnAndFalseWhileChecking() {
        assertTrue(ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true).offline)
        assertTrue(ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false).offline)
        assertFalse(ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = true).offline)
        assertFalse(ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true).offline)
    }

    @Test
    fun statusToneUsesSuccessWarningAndDanger() {
        val connected = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = true)
        val checking = ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true)
        val bridgeOffline = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val vpnOffline = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)

        assertEquals(StatusTone.SUCCESS, statusTone(StatusKind.BRIDGE, connected))
        assertEquals(StatusTone.WARNING, statusTone(StatusKind.BRIDGE, checking))
        assertEquals(StatusTone.DANGER, statusTone(StatusKind.BRIDGE, bridgeOffline))
        assertEquals(StatusTone.SUCCESS, statusTone(StatusKind.VPN, connected))
        assertEquals(StatusTone.DANGER, statusTone(StatusKind.VPN, vpnOffline))
        assertEquals(StatusTone.DANGER, statusTone(StatusKind.BRIDGE, vpnOffline))
    }

    @Test
    fun connectedKeepsBothIndicatorsWithSuccessTone() {
        val status = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = true)

        val indicators = statusIndicators(status)

        assertEquals(listOf(StatusKind.BRIDGE, StatusKind.VPN), indicators.map { it.kind })
        assertTrue(indicators.all { it.label == null })
        assertEquals(StatusTone.SUCCESS, indicators[0].tone)
        assertEquals(StatusTone.SUCCESS, indicators[1].tone)
        assertTrue(indicators.none { it.pulses })
    }

    @Test
    fun checkingAndOfflineKeepTheirLabelsAndTones() {
        val checking = statusIndicators(ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true))
        assertEquals(listOf(StatusKind.BRIDGE, StatusKind.VPN), checking.map { it.kind })
        assertEquals("Bridge checking", checking[0].label)
        assertNull(checking[1].label)
        assertEquals(StatusTone.WARNING, checking[0].tone)
        assertEquals(StatusTone.SUCCESS, checking[1].tone)
        assertTrue(checking[0].pulses)
        assertFalse(checking[1].pulses)

        val offline = statusIndicators(ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false))
        assertEquals(listOf(StatusKind.BRIDGE, StatusKind.VPN), offline.map { it.kind })
        assertEquals(listOf("Bridge offline", "VPN offline"), offline.map { it.label })
        assertEquals(listOf(StatusTone.DANGER, StatusTone.DANGER), offline.map { it.tone })
        assertTrue(offline.none { it.pulses })
    }

    @Test
    fun vpnReconnectRetriesUnloadedOrUnreachableScreensOnly() {
        assertFalse(shouldReloadOnVpnReconnect(connected = false, loaded = false, unreachable = false))
        assertFalse(shouldReloadOnVpnReconnect(connected = false, loaded = true, unreachable = true))
        assertTrue(shouldReloadOnVpnReconnect(connected = true, loaded = false, unreachable = false))
        assertTrue(shouldReloadOnVpnReconnect(connected = true, loaded = true, unreachable = true))
        assertFalse(shouldReloadOnVpnReconnect(connected = true, loaded = true, unreachable = false))
    }
}
