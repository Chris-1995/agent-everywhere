package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.StatusIndicator
import de.hohlbein.agenteverywhere.shared.StatusKind
import de.hohlbein.agenteverywhere.shared.StatusTone
import de.hohlbein.agenteverywhere.shared.statusIndicators

@Composable
fun AeStatusIndicators(status: ConnectionStatus, modifier: Modifier = Modifier) {
    val indicators = statusIndicators(status)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Labels grow to the left of the fixed icon pills, so the icons stay put when
        // the state changes.
        indicators.forEach { indicator ->
            indicator.label?.let { label ->
                Text(
                    label,
                    style = AeTheme.type.label,
                    color = statusColor(indicator.tone),
                    maxLines = 1,
                )
            }
        }
        indicators.forEach { indicator -> AeStatusPill(indicator, status) }
    }
}

@Composable
private fun AeStatusPill(indicator: StatusIndicator, status: ConnectionStatus) {
    val color = statusColor(indicator.tone)
    val background = statusBackground(indicator.tone)
    val description = indicator.label ?: when (indicator.kind) {
        StatusKind.BRIDGE -> "Bridge connected"
        StatusKind.VPN -> "VPN connected"
    }
    val alpha = if (indicator.pulses) {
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
        modifier = Modifier.testTag(
            when (indicator.kind) {
                StatusKind.BRIDGE -> "status_bridge"
                StatusKind.VPN -> "status_vpn"
            },
        ),
        shape = RoundedCornerShape(DesignTokens.Radius.Full.dp),
        color = background,
        contentColor = color,
    ) {
        Box(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space3.dp,
                vertical = DesignTokens.Spacing.Space1.dp,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = AeIcons.status(indicator.kind, status),
                contentDescription = description,
                modifier = Modifier
                    .size(DesignTokens.Spacing.Space4.dp)
                    .graphicsLayer { this.alpha = alpha },
                tint = color,
            )
        }
    }
}

@Composable
private fun statusColor(tone: StatusTone): Color = when (tone) {
    StatusTone.SUCCESS -> AeTheme.colors.success
    StatusTone.WARNING -> AeTheme.colors.warning
    StatusTone.DANGER -> AeTheme.colors.danger
}

@Composable
private fun statusBackground(tone: StatusTone): Color = when (tone) {
    StatusTone.SUCCESS -> AeTheme.colors.successSoft
    StatusTone.WARNING -> AeTheme.colors.warningSoft
    StatusTone.DANGER -> AeTheme.colors.dangerSoft
}
