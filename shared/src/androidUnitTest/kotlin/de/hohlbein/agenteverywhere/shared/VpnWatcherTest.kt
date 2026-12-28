package de.hohlbein.agenteverywhere.shared

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class VpnTestContext : ContextWrapper(null) {
    override fun getApplicationInfo(): ApplicationInfo =
        ApplicationInfo().apply { flags = ApplicationInfo.FLAG_DEBUGGABLE }
}

class VpnWatcherTest {
    private val originalReader = debugSettingReader

    @AfterTest
    fun restoreReader() {
        debugSettingReader = originalReader
    }

    @Test
    fun connectedHonorsDebugVpnSetting() {
        val context = VpnTestContext()
        debugSettingReader = { _, name -> if (name == DEBUG_VPN_CONNECTED_SETTING) "1" else null }

        assertTrue(VpnWatcher(context) {}.connected)
        assertTrue(isVpnConnected(context))
    }

    @Test
    fun connectedStaysOfflineWithoutSettingOrTransport() {
        val context = VpnTestContext()
        debugSettingReader = { _, _ -> null }

        assertFalse(VpnWatcher(context) {}.connected)
        assertFalse(isVpnConnected(context))
    }
}
