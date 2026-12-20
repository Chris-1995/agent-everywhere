package de.hohlbein.agenteverywhere

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.syncChannel
import de.hohlbein.agenteverywhere.shared.ui.AeDecisionPage

@Composable
fun DecisionPage(
    sessionId: String?,
    client: BridgeClient,
    onBack: (() -> Unit)? = null,
    vpnConnectedOverride: Boolean? = null,
) {
    val vpnConnected = vpnConnectedOverride ?: rememberVpnConnection()
    LaunchedEffect(sessionId) {
        sessionId?.let { client.syncChannel(it, "phone") }
    }
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    AeDecisionPage(
        sessionId = sessionId,
        client = client,
        onBack = onBack,
        vpnConnected = vpnConnected,
    )
}
