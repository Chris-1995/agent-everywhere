package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path

/** One JSON file per session under [directory], written atomically. */
class FileChatCacheStore(private val directory: Path) : ChatCacheStore {
    override fun load(sessionId: String): ChatCache? {
        val file = fileFor(sessionId)
        if (!Files.exists(file)) return null
        return runCatching {
            BridgeProtocolCodec.decodeChatCache(
                BridgeProtocolCodec.parseObject(
                    String(Files.readAllBytes(file), Charsets.UTF_8),
                ),
            )
        }.getOrNull()
    }

    override fun save(sessionId: String, cache: ChatCache) {
        val body = BridgeProtocolCodec.encodeChatCache(cache).toString()
        writeJsonAtomically(fileFor(sessionId), body)
    }

    override fun remove(sessionId: String) {
        runCatching { Files.deleteIfExists(fileFor(sessionId)) }
    }

    private fun fileFor(sessionId: String): Path {
        val name = sessionId.toByteArray(Charsets.UTF_8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return directory.resolve("$name.json")
    }
}
