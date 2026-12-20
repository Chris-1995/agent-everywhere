package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/** One JSON file per session under [directory], written atomically. */
class FileChatCacheStore(private val directory: Path) : ChatCacheStore {
    override fun load(sessionId: String): ChatCache? {
        val file = fileFor(sessionId)
        if (!Files.exists(file)) return null
        return runCatching {
            val obj = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
            val messagesJson = obj.optJSONArray("messages") ?: JSONArray()
            val messages = (0 until messagesJson.length()).mapNotNull { index ->
                val item = messagesJson.optJSONObject(index) ?: return@mapNotNull null
                Message(
                    role = item.optString("role"),
                    text = item.optString("text"),
                    time = item.optLong("time", 0L),
                    agent = item.optString("agent").takeIf { it.isNotBlank() },
                )
            }
            ChatCache(
                hash = if (obj.isNull("hash")) null else obj.optString("hash").takeIf { it.isNotBlank() },
                messages = messages,
            )
        }.getOrNull()
    }

    override fun save(sessionId: String, cache: ChatCache) {
        Files.createDirectories(directory)
        val messages = JSONArray()
        cache.messages.forEach { message ->
            val item = JSONObject()
                .put("role", message.role)
                .put("text", message.text)
                .put("time", message.time)
            message.agent?.let { item.put("agent", it) }
            messages.put(item)
        }
        val body = JSONObject()
            .put("hash", cache.hash ?: JSONObject.NULL)
            .put("messages", messages)
            .toString()
        val target = fileFor(sessionId)
        val temp = Files.createTempFile(directory, target.fileName.toString(), ".tmp")
        try {
            Files.write(temp, body.toByteArray(Charsets.UTF_8))
            runCatching {
                Files.move(
                    temp,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.getOrElse {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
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
