package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path

/** One JSON file holding the recently used model refs, newest first. */
class FileModelRecentsStore(private val file: Path) : ModelRecentsStore {
    override fun load(): List<ModelRef> {
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            BridgeProtocolCodec.decodeModelRecents(
                BridgeProtocolCodec.parseObject(
                    String(Files.readAllBytes(file), Charsets.UTF_8),
                ),
            )
        }.getOrDefault(emptyList())
    }

    override fun save(models: List<ModelRef>) {
        writeJsonAtomically(file, BridgeProtocolCodec.encodeModelRecents(models).toString())
    }
}
