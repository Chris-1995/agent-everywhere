package de.hohlbein.agenteverywhere.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ui.AeDecisionPage

@Composable
fun DesktopDecisionPage(
    sessionId: String,
    sessionTitle: String,
    client: BridgeClient,
    onBack: (() -> Unit)? = null,
) {
    AeDecisionPage(
        sessionId = sessionId,
        client = client,
        onBack = onBack,
        sessionTitle = sessionTitle,
        vpnConnected = true,
        contentPadding = DesignTokens.Spacing.Space6.dp,
    )
}
