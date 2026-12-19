package de.hohlbein.agenteverywhere.shared

// One mapping from status kind to drawable, shared by the car header and the phone indicators.
fun statusIconRes(kind: StatusKind, status: ConnectionStatus): Int = when (kind) {
    StatusKind.BRIDGE -> when (status.bridge) {
        BridgeStatus.CONNECTED -> R.drawable.ic_status_bridge
        // The car host renders header action icons statically, so checking uses its own
        // amber glyph (broken deck) instead of an animated vector that would never run.
        BridgeStatus.CHECKING -> R.drawable.ic_status_bridge_checking
        BridgeStatus.OFFLINE -> R.drawable.ic_status_bridge_offline
    }
    StatusKind.VPN -> when (status.vpn) {
        VpnStatus.CONNECTED -> R.drawable.ic_status_vpn
        VpnStatus.OFFLINE -> R.drawable.ic_status_vpn_offline
    }
}
