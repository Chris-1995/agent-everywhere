package de.hohlbein.agenteverywhere.desktop

import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopSettingsTest {
    private fun tempStore(): Pair<DesktopSettingsStore, java.nio.file.Path> {
        val dir = Files.createTempDirectory("ae-desktop-settings")
        val file = dir.resolve("desktop.properties")
        return DesktopSettingsStore(file) to file
    }

    @Test
    fun loadsDefaultsWhenNoFileExists() {
        val (store, _) = tempStore()

        val settings = store.load()

        assertEquals(DEFAULT_BRIDGE_URL, settings.bridgeUrl)
        assertEquals(DEFAULT_DESKTOP_CHANNEL, settings.channel)
    }

    @Test
    fun savesAndLoadsBridgeUrlAndChannel() {
        val (store, _) = tempStore()

        store.save(DesktopSettings(bridgeUrl = "http://192.168.1.20:8787/", channel = "car"))

        val loaded = store.load()
        assertEquals("http://192.168.1.20:8787", loaded.bridgeUrl)
        assertEquals("car", loaded.channel)
    }

    @Test
    fun normalizesBlankUrlAndUnknownChannel() {
        val (store, _) = tempStore()

        store.save(DesktopSettings(bridgeUrl = "  ", channel = "unknown"))

        val loaded = store.load()
        assertEquals(DEFAULT_BRIDGE_URL, loaded.bridgeUrl)
        assertEquals(DEFAULT_DESKTOP_CHANNEL, loaded.channel)
    }

    @Test
    fun malformedUrlsFallBackToTheDefault() {
        for (url in listOf("https://", "not a url", "ftp://example.test", "https:///path")) {
            val normalized = DesktopSettings(bridgeUrl = url).normalized()
            assertEquals(DEFAULT_BRIDGE_URL, normalized.bridgeUrl, url)
        }
    }

    @Test
    fun saveReportsFailureWhenTheConfigCannotBeWritten() {
        val dir = Files.createTempDirectory("ae-desktop-settings-fail")
        val blocker = dir.resolve("blocker")
        Files.writeString(blocker, "not a directory")
        val store = DesktopSettingsStore(blocker.resolve("desktop.properties"))

        val result = store.save(DesktopSettings(channel = "car"))

        assertTrue(result.isFailure)
    }

    @Test
    fun keepsAUsableBridgeUrl() {
        val normalized = DesktopSettings(
            bridgeUrl = " https://bridge.example.test:8445/ ",
        ).normalized()

        assertEquals("https://bridge.example.test:8445", normalized.bridgeUrl)
    }
}
