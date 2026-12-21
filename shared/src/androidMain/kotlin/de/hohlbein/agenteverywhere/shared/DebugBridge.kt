package de.hohlbein.agenteverywhere.shared

import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings

/**
 * Debug builds read the bridge URL from a device global setting so instrumented runs
 * and the Android Auto emulator job can point the car client at a local fake bridge.
 * Release builds always keep [DEFAULT_BRIDGE_URL]; the extra is ignored there.
 */
const val DEBUG_BRIDGE_URL_SETTING = "ae_debug_bridge_url"

fun debugBridgeUrl(context: Context): String? {
    val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    if (!debuggable) return null
    return runCatching {
        Settings.Global.getString(context.contentResolver, DEBUG_BRIDGE_URL_SETTING)
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}
