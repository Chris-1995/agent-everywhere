package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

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
        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val body = BridgeProtocolCodec.encodeModelRecents(models).toString()
        val temp = Files.createTempFile(parent, file.fileName.toString(), ".tmp")
        try {
            Files.write(temp, body.toByteArray(Charsets.UTF_8))
            runCatching {
                Files.move(
                    temp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.getOrElse {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }
}
