package de.hohlbein.agenteverywhere

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient

class MainActivity : ComponentActivity() {
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val sessionId = intent.getStringExtra("session_id")
        setContent {
            AgentEverywhereTheme {
                if (sessionId != null) {
                    DecisionPage(
                        sessionId = sessionId,
                        client = HttpBridgeClient(),
                    )
                } else {
                    PhoneApp(client = HttpBridgeClient())
                }
            }
        }
    }
}
