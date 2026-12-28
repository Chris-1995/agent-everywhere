package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path

/** One JSON file holding the device-local chat list and its metadata cache. */
class FileChatListStore(private val file: Path) : ChatListStore {
    override fun load(): List<ChatListEntry> {
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            BridgeProtocolCodec.decodeChatListEntries(
                BridgeProtocolCodec.parseObject(
                    String(Files.readAllBytes(file), Charsets.UTF_8),
                ),
            )
        }.getOrDefault(emptyList())
    }

    override fun save(entries: List<ChatListEntry>) {
        writeJsonAtomically(file, BridgeProtocolCodec.encodeChatListEntries(entries).toString())
    }
}
