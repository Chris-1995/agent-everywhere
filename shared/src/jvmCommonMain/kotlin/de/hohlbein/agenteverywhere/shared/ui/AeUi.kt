package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun AePrimaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = AeTheme.colors.primary,
            contentColor = AeTheme.colors.onPrimary,
            disabledContainerColor = AeTheme.colors.line,
            disabledContentColor = AeTheme.colors.inkMuted,
        ),
    ) {
        Text(label, style = AeTheme.type.label)
    }
}

@Composable
fun AeCenteredMessage(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(DesignTokens.Spacing.Space6.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
fun AeErrorRow(
    message: String,
    actionLabel: String = "Retry",
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f),
            style = AeTheme.type.body,
            color = AeTheme.colors.danger,
        )
        TextButton(onClick = onAction) {
            Text(actionLabel, style = AeTheme.type.label)
        }
    }
}

@Composable
fun rememberReconnect(
    key: Any? = Unit,
    vpnConnected: Boolean,
    loaded: Boolean,
    unreachable: Boolean,
    onReconnect: () -> Unit,
) {
    var initialized by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, vpnConnected) {
        if (!initialized) {
            initialized = true
        } else if (shouldReloadOnVpnReconnect(vpnConnected, loaded, unreachable)) {
            onReconnect()
        }
    }
}

fun formatTime(epochMillis: Long): String =
    DateTimeFormatter.ofPattern("HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMillis))
