package de.hohlbein.agenteverywhere

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import de.hohlbein.agenteverywhere.shared.isVpnConnected
import kotlinx.coroutines.launch

// One persistent watcher for the phone screens; VPN changes arrive through the callback.
@Composable
fun rememberVpnConnection(): Boolean {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf(isVpnConnected(context)) }
    DisposableEffect(context) {
        val watcher = VpnWatcher(context) { value ->
            scope.launch { connected = value }
        }
        watcher.start()
        onDispose { watcher.stop() }
    }
    return connected
}
