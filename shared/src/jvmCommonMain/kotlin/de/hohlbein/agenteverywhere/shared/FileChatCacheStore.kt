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
            val messagesJson = obj.optJSONArray("messages") ?: error("messages missing")
            val messages = (0 until messagesJson.length()).map { index ->
                val item = messagesJson.optJSONObject(index) ?: error("message not an object")
                val role = item.opt("role") as? String ?: error("role missing")
                val text = item.opt("text") as? String ?: error("text missing")
                if (role.isBlank()) error("role blank")
                val time = if (item.has("time")) {
                    (item.opt("time") as? Number)?.toLong() ?: error("time invalid")
                } else {
                    0L
                }
                Message(
                    role = role,
                    text = text,
                    time = time,
                    agent = item.optString("agent").takeIf { it.isNotBlank() },
                    activity = parseToolActivity(item.optJSONObject("activity")),
                    page = item.optString("page").takeIf { it.isNotBlank() },
                    id = item.optString("id").takeIf { it.isNotBlank() },
                )
            }
            ChatCache(
                hash = if (obj.isNull("hash")) null else obj.optString("hash").takeIf { it.isNotBlank() },
                messages = messages,
                olderNext = if (obj.isNull("olderNext")) null else obj.optString("olderNext").takeIf { it.isNotBlank() },
                olderExhausted = obj.optBoolean("olderExhausted", false),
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
            message.page?.let { item.put("page", it) }
            message.id?.let { item.put("id", it) }
            message.activity?.let { activity ->
                item.put(
                    "activity",
                    JSONObject()
                        .put("tool", activity.tool)
                        .put("label", activity.label)
                        .put("status", activity.status)
                        .put("input", activity.input),
                )
            }
            messages.put(item)
        }
        val body = JSONObject()
            .put("hash", cache.hash ?: JSONObject.NULL)
            .put("messages", messages)
            .put("olderNext", cache.olderNext ?: JSONObject.NULL)
            .put("olderExhausted", cache.olderExhausted)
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
