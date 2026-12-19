package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatusIconsTest {
    @Test
    fun mapsBridgeAndVpnStatesToSharedDrawables() {
        val connected = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = true)
        val checking = ConnectionStatus.of(BridgeStatus.CHECKING, vpnConnected = true)
        val bridgeOffline = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val vpnOffline = ConnectionStatus.of(BridgeStatus.CONNECTED, vpnConnected = false)

        val icons = listOf(
            statusIconRes(StatusKind.BRIDGE, connected),
            statusIconRes(StatusKind.BRIDGE, checking),
            statusIconRes(StatusKind.BRIDGE, bridgeOffline),
            statusIconRes(StatusKind.VPN, connected),
            statusIconRes(StatusKind.VPN, vpnOffline),
        )

        assertEquals(
            listOf(
                R.drawable.ic_status_bridge,
                R.drawable.ic_status_bridge_checking,
                R.drawable.ic_status_bridge_offline,
                R.drawable.ic_status_vpn,
                R.drawable.ic_status_vpn_offline,
            ),
            icons,
        )
        assertTrue(icons.all { it != 0 })
    }
}
