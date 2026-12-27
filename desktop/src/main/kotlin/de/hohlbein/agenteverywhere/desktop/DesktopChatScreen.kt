package de.hohlbein.agenteverywhere.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.ChatCacheStore
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ModelRecentsStore
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.ui.AeChatScreen

@Composable
fun DesktopChatScreen(
    session: Session,
    client: BridgeClient,
    onBack: () -> Unit,
    cache: ChatCacheStore? = null,
    modelRecents: ModelRecentsStore? = null,
) {
    var input by remember(session.id) { mutableStateOf("") }
    AeChatScreen(
        session = session,
        client = client,
        input = input,
        onInputChange = { input = it },
        onBack = onBack,
        vpnConnected = true,
        contentPadding = DesignTokens.Spacing.Space6.dp,
        cache = cache,
        modelRecents = modelRecents,
    )
}
