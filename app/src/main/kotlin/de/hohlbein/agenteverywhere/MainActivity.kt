package de.hohlbein.agenteverywhere

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sessionId = intent.getStringExtra("session_id")
        setContent {
            MaterialTheme {
                DecisionPage(
                    sessionId = sessionId,
                    client = HttpBridgeClient(),
                )
            }
        }
    }
}
