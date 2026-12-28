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

/**
 * Debug builds can report a connected VPN through a device global setting so the
 * emulator car E2E (which has no VPN transport) can open the Add Existing picker.
 * Release builds ignore the setting.
 */
const val DEBUG_VPN_CONNECTED_SETTING = "ae_debug_vpn_connected"

// Test seam: the JVM unit test cannot reach the stub Settings.Global implementation.
internal var debugSettingReader: (Context, String) -> String? = { context, name ->
    Settings.Global.getString(context.contentResolver, name)
}

fun debugVpnConnected(context: Context): Boolean? {
    val debuggable = runCatching {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }.getOrDefault(false)
    if (!debuggable) return null
    val value = runCatching {
        debugSettingReader(context, DEBUG_VPN_CONNECTED_SETTING)
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return value == "1" || value.equals("true", ignoreCase = true)
}

/**
 * Debug builds can prefill the car Add Existing search field through a device global
 * setting so the emulator car E2E can assert filtered picker rows without the car host
 * keyboard. Release builds ignore the setting.
 */
const val DEBUG_CAR_SEARCH_QUERY_SETTING = "ae_debug_car_search_query"

fun debugCarSearchQuery(context: Context): String? {
    val debuggable = runCatching {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }.getOrDefault(false)
    if (!debuggable) return null
    return runCatching {
        Settings.Global.getString(context.contentResolver, DEBUG_CAR_SEARCH_QUERY_SETTING)
    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}
