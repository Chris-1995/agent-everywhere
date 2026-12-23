package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import org.json.JSONObject

/** One JSON file holding the answer fingerprints the background watch already handled. */
class FileAnswerSeenStore(private val file: Path) : AnswerSeenStore {
    override fun load(): AnswerSeen {
        if (!Files.isRegularFile(file)) return AnswerSeen()
        return runCatching {
            val answers = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
                .optJSONObject("answers")
            val loaded = mutableMapOf<String, String>()
            if (answers != null) {
                for (key in answers.keys()) {
                    val value = answers.optString(key)
                    if (value.isNotEmpty()) loaded[key] = value
                }
            }
            AnswerSeen(loaded)
        }.getOrDefault(AnswerSeen())
    }

    override fun save(seen: AnswerSeen) {
        val answers = JSONObject()
        seen.answers.forEach { (sessionId, fingerprint) -> answers.put(sessionId, fingerprint) }
        writeJsonAtomically(file, JSONObject().put("answers", answers).toString())
    }
}
