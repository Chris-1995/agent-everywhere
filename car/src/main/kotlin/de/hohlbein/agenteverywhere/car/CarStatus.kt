package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.VpnStatus

enum class StatusKind { BRIDGE, VPN }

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

fun statusTint(kind: StatusKind, status: ConnectionStatus): CarColor = when (kind) {
    StatusKind.BRIDGE -> when (status.bridge) {
        BridgeStatus.CONNECTED -> CarTheme.success
        BridgeStatus.CHECKING -> CarTheme.warning
        BridgeStatus.OFFLINE -> CarTheme.danger
    }
    StatusKind.VPN -> when (status.vpn) {
        VpnStatus.CONNECTED -> CarTheme.success
        VpnStatus.OFFLINE -> CarTheme.danger
    }
}

// Header end actions in the car host do not carry two labelled indicators; offline text
// goes into a status row at the top of the list instead.
fun statusHeader(title: String, status: ConnectionStatus, context: Context?): Header {
    val builder = Header.Builder().setTitle(title)
    if (context != null) {
        StatusKind.entries.forEach { kind ->
            builder.addEndHeaderAction(
                Action.Builder()
                    .setIcon(CarTheme.icon(context, statusIconRes(kind, status), statusTint(kind, status)))
                    .build(),
            )
        }
    }
    return builder.build()
}

fun statusRows(status: ConnectionStatus): List<Row> =
    status.offlineLabels.map { Row.Builder().setTitle(it).build() }

// A VPN reconnect retries a load that failed before, and clears a stale offline state
// left by a failed send or decision on an already loaded screen.
fun shouldReloadOnVpnReconnect(connected: Boolean, loaded: Boolean, unreachable: Boolean): Boolean =
    connected && (!loaded || unreachable)
