package de.hohlbein.agenteverywhere.shared

import java.nio.file.Files
import java.nio.file.Path
import org.json.JSONArray
import org.json.JSONObject

/** One JSON file holding the recently used model refs, newest first. */
class FileModelRecentsStore(private val file: Path) : ModelRecentsStore {
    override fun load(): List<ModelRef> {
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            val obj = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
            val array = obj.optJSONArray("models") ?: error("models missing")
            (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: error("model not an object")
                val id = item.optString("id").trim()
                val provider = item.optString("providerID").trim()
                if (id.isEmpty() || provider.isEmpty()) error("model missing id")
                ModelRef(
                    id = id,
                    providerID = provider,
                    variant = if (item.isNull("variant")) {
                        null
                    } else {
                        item.optString("variant").trim().takeIf { it.isNotEmpty() }
                    },
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun save(models: List<ModelRef>) {
        val array = JSONArray()
        models.forEach { model ->
            val item = JSONObject()
                .put("id", model.id)
                .put("providerID", model.providerID)
            model.variant?.let { item.put("variant", it) }
            array.put(item)
        }
        val body = JSONObject().put("models", array).toString()
        writeJsonAtomically(file, body)
    }
}
