package de.hohlbein.agenteverywhere

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sessionId = intent.getStringExtra("session_id")
        setContent {
            AgentEverywhereTheme {
                DecisionPage(
                    sessionId = sessionId,
                    client = HttpBridgeClient(),
                )
            }
        }
    }
}
