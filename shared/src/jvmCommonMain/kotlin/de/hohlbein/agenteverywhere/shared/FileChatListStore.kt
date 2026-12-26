package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/** One JSON file holding the device-local chat list and its metadata cache. */
class FileChatListStore(private val file: Path) : ChatListStore {
    override fun load(): List<ChatListEntry> {
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            val obj = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
            val array = obj.optJSONArray("entries") ?: error("entries missing")
            (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: error("entry not an object")
                val sessionId = item.optString("sessionId")
                if (sessionId.isBlank()) error("sessionId missing")
                ChatListEntry(
                    sessionId = sessionId,
                    title = item.optString("title", ""),
                    preview = item.optString("preview", ""),
                    time = if (item.has("time")) {
                        (item.opt("time") as? Number)?.toLong() ?: error("time invalid")
                    } else {
                        0L
                    },
                    kind = SessionKind.fromWire(item.optString("kind")),
                    page = if (item.isNull("page")) {
                        null
                    } else {
                        item.optString("page").takeIf { it.isNotBlank() }
                    },
                    pages = parsePages(item.optJSONArray("pages")),
                ).applyMeta(
                    SessionMeta(
                        parentId = if (item.isNull("parentId")) {
                            null
                        } else {
                            item.optString("parentId").takeIf { it.isNotBlank() }
                        },
                        agent = if (item.isNull("agent")) {
                            null
                        } else {
                            item.optString("agent").takeIf { it.isNotBlank() }
                        },
                        status = item.optString("status", ""),
                        childrenRunning = item.optInt("childrenRunning", 0),
                        childrenCount = item.optInt("childrenCount", 0),
                    ),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun parsePages(array: JSONArray?): List<SessionPage> =
        if (array == null) {
            emptyList()
        } else {
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url")
                if (url.isBlank()) {
                    null
                } else {
                    SessionPage(
                        url = url,
                        title = item.optString("title", ""),
                        updated = if (item.has("updated")) {
                            (item.opt("updated") as? Number)?.toLong() ?: 0L
                        } else {
                            0L
                        },
                    )
                }
            }
        }

    override fun save(entries: List<ChatListEntry>) {
        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val array = JSONArray()
        entries.forEach { entry ->
            val item = JSONObject()
                .put("sessionId", entry.sessionId)
                .put("title", entry.title)
                .put("preview", entry.preview)
                .put("time", entry.time)
                .put("kind", entry.kind.wire)
            entry.page?.let { item.put("page", it) }
            val meta = entry.meta()
            meta.parentId?.let { item.put("parentId", it) }
            meta.agent?.let { item.put("agent", it) }
            if (meta.status.isNotBlank()) item.put("status", meta.status)
            if (meta.childrenRunning != 0) item.put("childrenRunning", meta.childrenRunning)
            if (meta.childrenCount != 0) item.put("childrenCount", meta.childrenCount)
            if (entry.pages.isNotEmpty()) {
                val pages = JSONArray()
                entry.pages.forEach { page ->
                    pages.put(
                        JSONObject()
                            .put("url", page.url)
                            .put("title", page.title)
                            .put("updated", page.updated),
                    )
                }
                item.put("pages", pages)
            }
            array.put(item)
        }
        val body = JSONObject().put("entries", array).toString()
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
