package de.hohlbein.agenteverywhere

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ui.AeDecisionPage

@Composable
fun DecisionPage(
    sessionId: String?,
    client: BridgeClient,
    onBack: (() -> Unit)? = null,
) {
    val vpnConnected = rememberVpnConnection()
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    AeDecisionPage(
        sessionId = sessionId,
        client = client,
        onBack = onBack,
        vpnConnected = vpnConnected,
    )
}
