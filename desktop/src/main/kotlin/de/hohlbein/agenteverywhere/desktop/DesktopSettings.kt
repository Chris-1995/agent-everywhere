package de.hohlbein.agenteverywhere.desktop

import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

const val DEFAULT_DESKTOP_CHANNEL = "notebook"

val DESKTOP_CHANNELS = listOf(
    ChannelChoice("notebook", "Notebook", "Screen, microphone, camera later"),
    ChannelChoice("phone", "Phone", "Short answers, one thing at a time"),
    ChannelChoice("car", "Car", "Speakerphone, at most two sentences"),
)

data class ChannelChoice(val id: String, val label: String, val description: String)

data class DesktopSettings(
    val bridgeUrl: String = DEFAULT_BRIDGE_URL,
    val channel: String = DEFAULT_DESKTOP_CHANNEL,
) {
    fun normalized(): DesktopSettings = copy(
        bridgeUrl = normalizeBridgeUrl(bridgeUrl),
        channel = channel.trim().takeIf { id -> DESKTOP_CHANNELS.any { it.id == id } }
            ?: DEFAULT_DESKTOP_CHANNEL,
    )
}

private fun normalizeBridgeUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return DEFAULT_BRIDGE_URL
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return DEFAULT_BRIDGE_URL
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return DEFAULT_BRIDGE_URL
    if (uri.host.isNullOrBlank()) return DEFAULT_BRIDGE_URL
    return trimmed
}

private fun defaultSettingsFile(): Path {
    val configDir = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
        ?: Paths.get(System.getProperty("user.home"), ".config").toString()
    return Paths.get(configDir, "agent-everywhere", "desktop.properties")
}

fun defaultDesktopChatCacheDir(): Path {
    val dataDir = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        ?: Paths.get(System.getProperty("user.home"), ".local", "share").toString()
    return Paths.get(dataDir, "agent-everywhere", "chat-cache")
}

fun defaultDesktopChatListFile(): Path =
    defaultDesktopChatCacheDir().parent.resolve("local-chats.json")

fun defaultDesktopModelRecentsFile(): Path =
    defaultDesktopChatCacheDir().parent.resolve("model-recents.json")

class DesktopSettingsStore(
    private val file: Path = defaultSettingsFile(),
) {
    fun load(): DesktopSettings {
        val properties = Properties()
        runCatching {
            if (Files.isRegularFile(file)) {
                Files.newBufferedReader(file).use { properties.load(it) }
            }
        }
        return DesktopSettings(
            bridgeUrl = properties.getProperty("bridgeUrl", DEFAULT_BRIDGE_URL),
            channel = properties.getProperty("channel", DEFAULT_DESKTOP_CHANNEL),
        ).normalized()
    }

    fun save(settings: DesktopSettings): Result<Unit> {
        val normalized = settings.normalized()
        val properties = Properties().apply {
            setProperty("bridgeUrl", normalized.bridgeUrl)
            setProperty("channel", normalized.channel)
        }
        return runCatching {
            file.parent?.let { Files.createDirectories(it) }
            Files.newBufferedWriter(file).use { properties.store(it, "Agent Everywhere desktop") }
        }
    }

}
