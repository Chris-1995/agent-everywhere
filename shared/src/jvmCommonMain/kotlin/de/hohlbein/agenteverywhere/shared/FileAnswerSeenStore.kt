package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path

/** One JSON file holding the answer fingerprints the background watch already handled. */
class FileAnswerSeenStore(private val file: Path) : AnswerSeenStore {
    override fun load(): AnswerSeen {
        if (!Files.isRegularFile(file)) return AnswerSeen()
        return runCatching {
            BridgeProtocolCodec.decodeAnswerSeen(
                BridgeProtocolCodec.parseObject(
                    String(Files.readAllBytes(file), Charsets.UTF_8),
                ),
            )
        }.getOrDefault(AnswerSeen())
    }

    override fun save(seen: AnswerSeen) {
        writeJsonAtomically(file, BridgeProtocolCodec.encodeAnswerSeen(seen).toString())
    }
}
