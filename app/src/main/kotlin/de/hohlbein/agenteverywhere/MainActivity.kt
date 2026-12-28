package de.hohlbein.agenteverywhere

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import de.hohlbein.agenteverywhere.car.EXTRA_SESSION_ID
import de.hohlbein.agenteverywhere.car.EXTRA_SESSION_KIND
import de.hohlbein.agenteverywhere.car.EXTRA_SESSION_TITLE
import de.hohlbein.agenteverywhere.car.NotificationReplyService
import de.hohlbein.agenteverywhere.car.cancelAnswerNotification
import de.hohlbein.agenteverywhere.car.ensureMessageChannel
import de.hohlbein.agenteverywhere.car.scheduleAnswerWatch
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.ui.AgentEverywhereTheme

class MainActivity : ComponentActivity() {
    companion object {
        // Instrumentation tests point the real activity at a local fake bridge.
        const val EXTRA_BRIDGE_URL = "bridge_url"
        const val EXTRA_VPN_CONNECTED = "vpn_connected"
    }

    private var openSession by mutableStateOf<Session?>(null)
    private var openRequest by mutableStateOf(0)
    private var vpnOverride: Boolean? = null

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        ensureMessageChannel(this)
        scheduleAnswerWatch(this)
        applyIntent(intent)
        val bridgeUrl = debugBridgeUrl(intent)
        NotificationReplyService.bridgeUrl = bridgeUrl ?: DEFAULT_BRIDGE_URL
        val vpnConnected = debugVpnConnected(intent)
        vpnOverride = vpnConnected
        PhoneWatchService.start(this, bridgeUrl ?: DEFAULT_BRIDGE_URL, vpnConnected)
        setContent {
            AgentEverywhereTheme {
                val client = remember { HttpBridgeClient(bridgeUrl ?: DEFAULT_BRIDGE_URL) }
                PhoneApp(
                    client = client,
                    initialSession = openSession,
                    openRequest = openRequest,
                    vpnConnectedOverride = vpnConnected,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntent(intent)
        debugBridgeUrl(intent)?.let { NotificationReplyService.bridgeUrl = it }
        debugVpnConnected(intent)?.let { vpnOverride = it }
        PhoneWatchService.start(
            this,
            debugBridgeUrl(intent) ?: NotificationReplyService.bridgeUrl,
            vpnOverride,
        )
    }

    private fun debugBridgeUrl(intent: Intent): String? {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return if (debuggable) intent.getStringExtra(EXTRA_BRIDGE_URL) else null
    }

    private fun debugVpnConnected(intent: Intent): Boolean? {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!debuggable || !intent.hasExtra(EXTRA_VPN_CONNECTED)) return null
        return intent.getBooleanExtra(EXTRA_VPN_CONNECTED, false)
    }

    private fun applyIntent(intent: Intent) {
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: return
        // The session is being opened, so its answer card is read; the screen keeps it
        // quiet while it stays resumed (SessionPresence).
        cancelAnswerNotification(this, sessionId)
        // Older decision links carry only the id; route them through PhoneApp so the
        // session is added to the device-local list like any other open.
        val kind = intent.getStringExtra(EXTRA_SESSION_KIND) ?: SessionKind.DECISION.wire
        openSession = Session(
            id = sessionId,
            title = intent.getStringExtra(EXTRA_SESSION_TITLE).orEmpty(),
            kind = SessionKind.fromWire(kind),
        )
        openRequest++
    }
}
