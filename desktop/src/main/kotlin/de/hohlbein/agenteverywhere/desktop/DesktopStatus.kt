package de.hohlbein.agenteverywhere.desktop

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.StatusKind
import de.hohlbein.agenteverywhere.shared.StatusTone
import de.hohlbein.agenteverywhere.shared.VpnStatus
import de.hohlbein.agenteverywhere.shared.statusTone

@Composable
fun DesktopStatusIndicators(status: ConnectionStatus, modifier: Modifier = Modifier) {
    val visible = StatusKind.entries.filter { kind ->
        when (kind) {
            StatusKind.BRIDGE -> status.bridge != BridgeStatus.CONNECTED
            StatusKind.VPN -> status.vpn != VpnStatus.CONNECTED
        }
    }
    if (visible.isEmpty()) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visible.forEach { kind -> StatusPill(kind, status) }
    }
}

@Composable
private fun StatusPill(kind: StatusKind, status: ConnectionStatus) {
    val tone = statusTone(kind, status)
    val color = when (tone) {
        StatusTone.SUCCESS -> AeTheme.colors.success
        StatusTone.WARNING -> AeTheme.colors.warning
        StatusTone.DANGER -> AeTheme.colors.danger
    }
    val background = when (tone) {
        StatusTone.SUCCESS -> AeTheme.colors.successSoft
        StatusTone.WARNING -> AeTheme.colors.warningSoft
        StatusTone.DANGER -> AeTheme.colors.dangerSoft
    }
    val label = when (kind) {
        StatusKind.BRIDGE -> status.bridgeLabel
            ?: "Bridge checking".takeIf { status.bridgePulses }
        StatusKind.VPN -> status.vpnLabel
    }
    val checking = kind == StatusKind.BRIDGE && status.bridgePulses
    val alpha = if (checking) {
        val transition = rememberInfiniteTransition(label = "bridge-checking")
        val pulse by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(700),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "bridge-checking-alpha",
        )
        pulse
    } else {
        1f
    }
    Surface(
        shape = RoundedCornerShape(DesignTokens.Radius.Full.dp),
        color = background,
        contentColor = color,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space3.dp,
                vertical = DesignTokens.Spacing.Space1.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = AeDesktopIcons.status(kind, status),
                contentDescription = label,
                modifier = Modifier
                    .size(DesignTokens.Spacing.Space4.dp)
                    .graphicsLayer { this.alpha = alpha },
                tint = color,
            )
            if (label != null) {
                Text(label, style = AeTheme.type.label, color = color)
            }
        }
    }
}
