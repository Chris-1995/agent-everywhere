package de.hohlbein.agenteverywhere.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import de.hohlbein.agenteverywhere.shared.ui.AgentEverywhereTheme

fun main() = application {
    val windowState = rememberWindowState(width = 1040.dp, height = 760.dp)
    Window(
        onCloseRequest = ::exitApplication,
        title = "Agent Everywhere",
        state = windowState,
    ) {
        AgentEverywhereTheme(darkTheme = isSystemInDarkTheme()) {
            DesktopApp()
        }
    }
}
