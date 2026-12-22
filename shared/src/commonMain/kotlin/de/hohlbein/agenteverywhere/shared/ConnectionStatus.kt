package de.hohlbein.agenteverywhere.shared

enum class BridgeStatus { CONNECTED, CHECKING, OFFLINE }

enum class VpnStatus { CONNECTED, OFFLINE }

enum class StatusKind { BRIDGE, VPN }

enum class StatusTone { SUCCESS, WARNING, DANGER }

data class ConnectionStatus(
    val bridge: BridgeStatus = BridgeStatus.CONNECTED,
    val vpn: VpnStatus = VpnStatus.CONNECTED,
) {
    val bridgeLabel: String? get() = BRIDGE_OFFLINE.takeIf { bridge == BridgeStatus.OFFLINE }
    val vpnLabel: String? get() = VPN_OFFLINE.takeIf { vpn == VpnStatus.OFFLINE }
    val bridgePulses: Boolean get() = bridge == BridgeStatus.CHECKING
    val offlineLabels: List<String> get() = listOfNotNull(bridgeLabel, vpnLabel)
    val offline: Boolean get() = bridge == BridgeStatus.OFFLINE || vpn == VpnStatus.OFFLINE

    companion object {
        const val BRIDGE_OFFLINE = "Bridge offline"
        const val BRIDGE_CHECKING = "Bridge checking"
        const val VPN_OFFLINE = "VPN offline"

        fun of(bridge: BridgeStatus, vpnConnected: Boolean): ConnectionStatus =
            if (vpnConnected) {
                ConnectionStatus(bridge, VpnStatus.CONNECTED)
            } else {
                // Without the VPN transport the bridge is unreachable too.
                ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)
            }
    }
}

fun bridgeStatus(checking: Boolean, unreachable: Boolean): BridgeStatus = when {
    unreachable -> BridgeStatus.OFFLINE
    checking -> BridgeStatus.CHECKING
    else -> BridgeStatus.CONNECTED
}

fun statusTone(kind: StatusKind, status: ConnectionStatus): StatusTone = when (kind) {
    StatusKind.BRIDGE -> when (status.bridge) {
        BridgeStatus.CONNECTED -> StatusTone.SUCCESS
        BridgeStatus.CHECKING -> StatusTone.WARNING
        BridgeStatus.OFFLINE -> StatusTone.DANGER
    }
    StatusKind.VPN -> when (status.vpn) {
        VpnStatus.CONNECTED -> StatusTone.SUCCESS
        VpnStatus.OFFLINE -> StatusTone.DANGER
    }
}

data class StatusIndicator(
    val kind: StatusKind,
    val label: String?,
    val tone: StatusTone,
    val pulses: Boolean,
)

// Both indicators stay visible in every state; connected has no label and shows success tone.
fun statusIndicators(status: ConnectionStatus): List<StatusIndicator> =
    StatusKind.entries.map { kind ->
        val label = when (kind) {
            StatusKind.BRIDGE -> when (status.bridge) {
                BridgeStatus.CONNECTED -> null
                BridgeStatus.CHECKING -> ConnectionStatus.BRIDGE_CHECKING
                BridgeStatus.OFFLINE -> ConnectionStatus.BRIDGE_OFFLINE
            }
            StatusKind.VPN -> when (status.vpn) {
                VpnStatus.CONNECTED -> null
                VpnStatus.OFFLINE -> ConnectionStatus.VPN_OFFLINE
            }
        }
        StatusIndicator(
            kind = kind,
            label = label,
            tone = statusTone(kind, status),
            pulses = kind == StatusKind.BRIDGE && status.bridgePulses,
        )
    }

// A VPN reconnect retries a load that failed before, and clears a stale offline state
// left by a failed send or decision on an already loaded screen.
fun shouldReloadOnVpnReconnect(connected: Boolean, loaded: Boolean, unreachable: Boolean): Boolean =
    connected && (!loaded || unreachable)
